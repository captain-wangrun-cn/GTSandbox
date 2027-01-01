package work.wstudio.gtsandbox.client.gui;

import com.google.gson.JsonArray;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import com.mojang.math.Axis;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.loading.FMLPaths;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.api.pose.ActionClip;
import work.wstudio.gtsandbox.api.pose.ActionClipCatalog;
import work.wstudio.gtsandbox.api.pose.ActionPackCodec;
import work.wstudio.gtsandbox.api.pose.PoseBoneFrame;
import work.wstudio.gtsandbox.api.pose.PoseKeyframe;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;
import work.wstudio.gtsandbox.network.ModNetwork;
import work.wstudio.gtsandbox.network.PoseStudioPackets;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Pose Studio 摆拍与动作编辑器界面（仅 {@code Dist.CLIENT}）。
 * <p>
 * 采用“顶栏 + 左/中/右三栏 + 底部独立时间轴”的响应式深色终端布局：
 * <ul>
 *   <li>顶栏：标题、状态反馈、透明背景（实景透视）切换与关闭按钮；</li>
 *   <li>左栏：「骨骼」/「预设」双标签可滚动列表（支持滚轮与滚动条拖拽，完整覆盖 15 块可调骨骼与全部 {@link ActionClipCatalog} 动作预设）；</li>
 *   <li>中栏：实时 3D 巨大娘预览视口（左键旋转视角、滚轮缩放视距、右键上下微移、实时同步姿态与时间轴播放）；</li>
 *   <li>右栏：当前骨骼参数调节（按骨骼自由度显示旋转滑块，选中骨盆支持旋转/位移一键切换）与 6 项精简姿态工具；</li>
 *   <li>底栏：带关键帧标记的独立时间轴滑块、帧操作（增删/插值曲线/循环）与播放/停止/JSON 导入导出控制。</li>
 * </ul>
 */
@OnlyIn(Dist.CLIENT)
public class GiantessPoseStudioScreen extends Screen {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final int MAX_PANEL_W = 660;
    private static final int MAX_PANEL_H = 388;
    private static final int TITLE_BAR_H = 22;
    private static final int FULL_BRIGHT_LIGHT = 15728880;
    private static final float BASE_MODEL_HEIGHT_BLOCKS = 2.0F;
    private static final long PREVIEW_SEND_INTERVAL_MS = 35L;

    private static final int LEFT_TAB_BONES = 0;
    private static final int LEFT_TAB_PRESETS = 1;

    private static final String[] EASINGS = {"smoothstep", "linear", "ease_in", "ease_out", "step"};

    /** 左侧骨骼列表分组与条目（包含分组标题行与 15 块可编辑骨骼）。 */
    private static final List<BoneListEntry> BONE_ENTRIES = List.of(
            BoneListEntry.header("核心躯干"),
            BoneListEntry.bone(GiantessBoneSlot.PELVIS),
            BoneListEntry.bone(GiantessBoneSlot.TORSO),
            BoneListEntry.bone(GiantessBoneSlot.HEAD),
            BoneListEntry.header("手臂与手腕"),
            BoneListEntry.bone(GiantessBoneSlot.LEFT_ARM_UPPER),
            BoneListEntry.bone(GiantessBoneSlot.LEFT_ARM_LOWER),
            BoneListEntry.bone(GiantessBoneSlot.LEFT_HAND),
            BoneListEntry.bone(GiantessBoneSlot.RIGHT_ARM_UPPER),
            BoneListEntry.bone(GiantessBoneSlot.RIGHT_ARM_LOWER),
            BoneListEntry.bone(GiantessBoneSlot.RIGHT_HAND),
            BoneListEntry.header("腿部与脚掌"),
            BoneListEntry.bone(GiantessBoneSlot.LEFT_LEG_UPPER),
            BoneListEntry.bone(GiantessBoneSlot.LEFT_LEG_LOWER),
            BoneListEntry.bone(GiantessBoneSlot.LEFT_FOOT),
            BoneListEntry.bone(GiantessBoneSlot.RIGHT_LEG_UPPER),
            BoneListEntry.bone(GiantessBoneSlot.RIGHT_LEG_LOWER),
            BoneListEntry.bone(GiantessBoneSlot.RIGHT_FOOT)
    );

    private static final List<GiantessBoneSlot> EDITABLE_BONES = List.of(
            GiantessBoneSlot.PELVIS,
            GiantessBoneSlot.TORSO,
            GiantessBoneSlot.HEAD,
            GiantessBoneSlot.LEFT_ARM_UPPER,
            GiantessBoneSlot.LEFT_ARM_LOWER,
            GiantessBoneSlot.LEFT_HAND,
            GiantessBoneSlot.RIGHT_ARM_UPPER,
            GiantessBoneSlot.RIGHT_ARM_LOWER,
            GiantessBoneSlot.RIGHT_HAND,
            GiantessBoneSlot.LEFT_LEG_UPPER,
            GiantessBoneSlot.LEFT_LEG_LOWER,
            GiantessBoneSlot.LEFT_FOOT,
            GiantessBoneSlot.RIGHT_LEG_UPPER,
            GiantessBoneSlot.RIGHT_LEG_LOWER,
            GiantessBoneSlot.RIGHT_FOOT
    );

    // ==================== 编辑器状态 ====================
    private final UUID giantessUuid;
    @Nullable
    private final Screen parentScreen;

    private final List<PoseKeyframe> keyframes = new ArrayList<>();
    private int currentKeyframeIndex = 0;
    private GiantessBoneSlot selectedBone = GiantessBoneSlot.TORSO;
    private boolean pelvisOffsetMode = false;
    private int leftTab = LEFT_TAB_BONES;
    private boolean transparentBg = false;

    private int durationTicks = 40;
    private float currentPreviewTick = 0.0F;
    private boolean loop = true;
    private boolean frozen = true;
    private boolean snapMode = true;
    private boolean timelinePlaying = false;
    private boolean fullClipSynced = false;
    private ActionClip.BlendMode blendMode = ActionClip.BlendMode.OVERRIDE;
    private String poseId = "local:studio_pose";
    private String poseDisplayName = "Pose Studio 作品";
    @Nullable
    private String loadedPresetId = null;
    private String statusMessage = "";

    // 网络节流与待发送脏标记
    private long lastPreviewSendMs = 0L;
    private boolean pendingKeyframePreview = false;
    private boolean pendingSeekPreview = false;
    private float pendingSeekTick = 0.0F;

    // 3D 实时预览相机交互状态
    private float previewYaw = 22.0F;
    private float previewPitch = 0.0F;
    private float previewZoom = 1.0F;
    private float previewPanY = 0.0F;
    private boolean draggingRotate = false;
    private boolean draggingPan = false;

    // 左侧可滚动列表状态（像素级平滑滚动 + 滚动条拖拽）
    private List<ActionClip> cachedPresets = List.of();
    private int boneScrollPx = 0;
    private int presetScrollPx = 0;
    private boolean draggingScrollbar = false;
    private int scrollbarDragOffsetY = 0;
    private int scrollTrackX;
    private int scrollTrackY;
    private int scrollTrackW;
    private int scrollTrackH;
    private int scrollThumbY;
    private int scrollThumbH;

    // ==================== 响应式布局缓存（computeLayout / rebuildWidgets / render 同源） ====================
    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;

    private int headerBtnLeftX;

    private int bodyY;
    private int bodyH;
    private int leftX;
    private int leftW;
    private int leftTabH;
    private int listAreaY;
    private int listAreaH;
    private int boneHeaderRowH;
    private int boneItemRowH;
    private int presetItemRowH;

    private int centerX;
    private int centerW;
    private int stageX;
    private int stageY;
    private int stageW;
    private int stageH;
    @Nullable
    private TerminalButton resetCameraBtn;

    private int rightX;
    private int rightW;
    private int inspectorY;
    private int inspectorH;
    private int inspectorSlidersBottomY;
    private int toolCardY;
    private int toolCardH;
    private boolean compactTools;

    private int dockY;
    private int dockH;
    private int dockGap;
    private int dockRowH;
    private int dockRowGap;
    private int dockPad;

    @Nullable
    private StudioSlider timelineSlider;

    public GiantessPoseStudioScreen(UUID giantessUuid, @Nullable Screen parentScreen) {
        super(Component.translatable("gtsandbox.gui.pose_studio.title"));
        this.giantessUuid = giantessUuid;
        this.parentScreen = parentScreen;
        this.keyframes.add(new PoseKeyframe(0, "smoothstep", new EnumMap<>(GiantessBoneSlot.class)));
        this.keyframes.add(new PoseKeyframe(40, "smoothstep", new EnumMap<>(GiantessBoneSlot.class)));
    }

    @Override
    protected void init() {
        super.init();
        this.ensureKeyframesNonEmpty();
        this.refreshPresetCache();
        this.computeLayout();
        this.rebuildWidgets();
    }

    private void refreshPresetCache() {
        this.cachedPresets = new ArrayList<>(ActionClipCatalog.getAll());
    }

    private void computeLayout() {
        this.panelW = Math.min(MAX_PANEL_W, Math.max(260, this.width - 12));
        this.panelH = Math.min(MAX_PANEL_H, Math.max(200, this.height - 10));
        this.panelX = Math.max(2, (this.width - this.panelW) / 2);
        this.panelY = Math.max(2, (this.height - this.panelH) / 2);
        if (this.panelX + this.panelW > this.width - 2) {
            this.panelW = Math.max(240, this.width - this.panelX - 2);
        }
        if (this.panelY + this.panelH > this.height - 2) {
            this.panelH = Math.max(190, this.height - this.panelY - 2);
        }

        boolean compactH = this.panelH < 284;

        // 1. 底部独立时间轴工具栏（3 整行：进度滑块 + 关键帧控制 + 播放与文件操作）
        this.dockPad = compactH ? 4 : 5;
        this.dockRowGap = compactH ? 3 : 4;
        this.dockRowH = compactH ? 16 : 18;
        this.dockH = this.dockPad * 2 + this.dockRowH * 3 + this.dockRowGap * 2;
        this.dockY = this.panelY + this.panelH - this.dockH - 4;
        this.dockGap = compactH ? 5 : 6;

        // 2. 中部三栏区域（严格与顶栏、底栏留出明确间距）
        int pad = 6;
        int colGap = 6;
        this.bodyY = this.panelY + TITLE_BAR_H + 5;
        this.bodyH = Math.max(108, this.dockY - this.dockGap - this.bodyY);

        // 严格保证 leftW + centerW + rightW == availW，杜绝任何宽度溢出或重叠
        int availW = Math.max(220, this.panelW - pad * 2 - colGap * 2);
        this.leftW = Mth.clamp(Math.round(availW * 0.255F), 94, 162);
        this.rightW = Mth.clamp(Math.round(availW * 0.345F), 132, 218);
        this.centerW = availW - this.leftW - this.rightW;
        int minCenterW = Math.min(130, Math.max(84, Math.round(availW * 0.30F)));
        if (this.centerW < minCenterW) {
            int deficit = minCenterW - this.centerW;
            int cutLeft = deficit / 2;
            int cutRight = deficit - cutLeft;
            this.leftW = Math.max(84, this.leftW - cutLeft);
            this.rightW = Math.max(118, this.rightW - cutRight);
            this.centerW = Math.max(60, availW - this.leftW - this.rightW);
        }

        this.leftX = this.panelX + pad;
        this.centerX = this.leftX + this.leftW + colGap;
        this.rightX = this.centerX + this.centerW + colGap;

        // 3. 左栏：双标签 + 可滚动列表
        this.leftTabH = compactH ? 16 : 18;
        this.listAreaY = this.bodyY + this.leftTabH + 4;
        this.listAreaH = Math.max(56, this.bodyH - this.leftTabH - 4);
        this.boneHeaderRowH = compactH ? 13 : 15;
        this.boneItemRowH = compactH ? 16 : 18;
        this.presetItemRowH = compactH ? 24 : 28;
        this.clampActiveListScroll();
        this.updateScrollbarMetrics();

        // 4. 中栏：实时 3D 预览视口
        this.stageX = this.centerX;
        this.stageY = this.bodyY;
        this.stageW = this.centerW;
        this.stageH = this.bodyH;

        // 5. 右栏：上方骨骼参数调节卡 + 下方 6 项精简姿态工具卡
        int rightCardGap = compactH ? 4 : 5;
        this.compactTools = this.bodyH < 176;
        int toolBtnH = this.compactTools ? 14 : 18;
        int toolRowGap = this.compactTools ? 2 : 4;
        int toolPad = this.compactTools ? 3 : 5;
        int toolHeaderH = this.compactTools ? 0 : 14;
        this.toolCardH = toolPad * 2 + toolHeaderH + toolBtnH * 3 + toolRowGap * 2;
        this.toolCardY = this.bodyY + this.bodyH - this.toolCardH;
        this.inspectorY = this.bodyY;
        this.inspectorH = Math.max(64, this.toolCardY - rightCardGap - this.inspectorY);
    }

    @Override
    protected void rebuildWidgets() {
        this.clearWidgets();
        this.ensureKeyframesNonEmpty();
        this.resetCameraBtn = null;
        this.timelineSlider = null;

        this.buildHeaderWidgets();
        this.buildLeftTabWidgets();
        this.buildCenterStageWidgets();
        this.buildRightInspectorWidgets();
        this.buildRightToolWidgets();
        this.buildBottomDockWidgets();
    }

    // ==================== 1. 顶栏按钮 ====================
    private void buildHeaderWidgets() {
        int closeSize = 15;
        int closeX = this.panelX + this.panelW - closeSize - 4;
        int btnY = this.panelY + (TITLE_BAR_H - closeSize) / 2;

        this.addRenderableWidget(TerminalButton.of(
                closeX, btnY, closeSize, closeSize,
                Component.literal("×"),
                btn -> this.onClose(),
                TerminalButton.Variant.CLOSE,
                Tooltip.create(Component.literal("关闭 Pose Studio 编辑器"))
        ));

        String transText = this.transparentBg ? "透明背景: 开" : "透明背景: 关";
        int transW = Math.max(60, this.font.width(transText) + 12);
        int transX = closeX - transW - 4;
        this.headerBtnLeftX = transX;
        this.addRenderableWidget(TerminalButton.of(
                transX, btnY, transW, closeSize,
                Component.literal(transText),
                btn -> {
                    this.transparentBg = !this.transparentBg;
                    this.statusMessage = this.transparentBg
                            ? "已开启透明背景：可直接透视观察世界中的实景站位"
                            : "已切换回 3D 预览展台模式";
                    this.rebuildWidgets();
                },
                this.transparentBg ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION,
                Tooltip.create(Component.literal("切换透明背景（隐藏暗幕与展台底板，透视观察世界中的巨大娘实景站位）"))
        ));
    }

    // ==================== 2. 左栏双标签（骨骼 / 预设） ====================
    private void buildLeftTabWidgets() {
        int gap = 2;
        int tabW = (this.leftW - gap) / 2;
        int rightTabW = this.leftW - tabW - gap;

        String boneTabText = this.leftW >= 122 ? ("骨骼(" + EDITABLE_BONES.size() + ")") : "骨骼";
        String presetTabText = this.leftW >= 122 ? ("预设(" + this.cachedPresets.size() + ")") : "预设";

        this.addRenderableWidget(TerminalButton.of(
                this.leftX, this.bodyY, tabW, this.leftTabH,
                Component.literal(boneTabText),
                btn -> {
                    if (this.leftTab != LEFT_TAB_BONES) {
                        this.leftTab = LEFT_TAB_BONES;
                        this.clampActiveListScroll();
                        this.updateScrollbarMetrics();
                        this.rebuildWidgets();
                    }
                },
                this.leftTab == LEFT_TAB_BONES ? TerminalButton.Variant.TAB_ACTIVE : TerminalButton.Variant.TAB,
                Tooltip.create(Component.literal("按分组选择可调骨骼（支持鼠标滚轮滚动）"))
        ));

        this.addRenderableWidget(TerminalButton.of(
                this.leftX + tabW + gap, this.bodyY, rightTabW, this.leftTabH,
                Component.literal(presetTabText),
                btn -> {
                    if (this.leftTab != LEFT_TAB_PRESETS) {
                        this.leftTab = LEFT_TAB_PRESETS;
                        this.refreshPresetCache();
                        this.clampActiveListScroll();
                        this.updateScrollbarMetrics();
                        this.rebuildWidgets();
                    }
                },
                this.leftTab == LEFT_TAB_PRESETS ? TerminalButton.Variant.TAB_ACTIVE : TerminalButton.Variant.TAB,
                Tooltip.create(Component.literal("浏览内置、扩展与本地动作预设，一键载入预览并微调"))
        ));
    }

    // ==================== 3. 中栏 3D 预览视口轻量复位按钮 ====================
    private void buildCenterStageWidgets() {
        if (this.transparentBg) {
            return;
        }
        int btnW = this.stageW >= 168 ? 42 : 28;
        int btnH = 14;
        int bx = this.stageX + this.stageW - btnW - 4;
        int by = this.stageY + 4;
        String label = btnW >= 40 ? "复位视角" : "复位";
        this.resetCameraBtn = TerminalButton.of(
                bx, by, btnW, btnH,
                Component.literal(label),
                btn -> {
                    this.previewYaw = 22.0F;
                    this.previewPitch = 0.0F;
                    this.previewZoom = 1.0F;
                    this.previewPanY = 0.0F;
                },
                TerminalButton.Variant.OPTION,
                Tooltip.create(Component.literal("重置 3D 预览视角（旋转 / 俯仰 / 缩放 / 居中）"))
        );
        this.addRenderableWidget(this.resetCameraBtn);
    }

    // ==================== 4. 右栏当前骨骼滑块区 ====================
    private void buildRightInspectorWidgets() {
        int padX = 5;
        int innerX = this.rightX + padX;
        int innerW = this.rightW - padX * 2;
        boolean compact = this.inspectorH < 102;
        int headerH = compact ? 16 : 20;

        // 选中骨盆时在标题行右侧放置「旋转 / 位移」切换，零额外纵向开销
        if (this.selectedBone == GiantessBoneSlot.PELVIS) {
            int subBtnW = innerW >= 152 ? 32 : 26;
            int subBtnH = compact ? 13 : 14;
            int subY = this.inspectorY + (compact ? 2 : 4);
            int subGap = 2;
            int offX = innerX + innerW - subBtnW;
            int rotX = offX - subBtnW - subGap;

            this.addRenderableWidget(TerminalButton.of(
                    rotX, subY, subBtnW, subBtnH,
                    Component.literal("旋转"),
                    btn -> {
                        if (this.pelvisOffsetMode) {
                            this.pelvisOffsetMode = false;
                            this.rebuildWidgets();
                        }
                    },
                    !this.pelvisOffsetMode ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION,
                    Tooltip.create(Component.literal("调节骨盆俯仰 / 偏航 / 侧倾旋转角"))
            ));
            this.addRenderableWidget(TerminalButton.of(
                    offX, subY, subBtnW, subBtnH,
                    Component.literal("位移"),
                    btn -> {
                        if (!this.pelvisOffsetMode) {
                            this.pelvisOffsetMode = true;
                            this.rebuildWidgets();
                        }
                    },
                    this.pelvisOffsetMode ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION,
                    Tooltip.create(Component.literal("调节骨盆左右 / 升降 / 前后像素位移"))
            ));
        } else {
            this.pelvisOffsetMode = false;
        }

        int sliderStartY = this.inspectorY + headerH + (compact ? 2 : 4);
        int sliderAvailH = Math.max(40, this.inspectorY + this.inspectorH - sliderStartY - (compact ? 3 : 5));
        int sliderGap = compact ? 2 : 5;
        int sliderH = Mth.clamp((sliderAvailH - sliderGap * 2) / 3, 12, 20);
        if (!compact && sliderAvailH > 94) {
            // 留出底部摘要区空间，滑块保持精致紧凑
            sliderH = 19;
            sliderGap = 5;
        }

        PoseBoneFrame curFrame = this.getOrCreateCurrentFrame(this.selectedBone);
        if (this.selectedBone == GiantessBoneSlot.PELVIS && this.pelvisOffsetMode) {
            this.addBoneSlider(innerX, sliderStartY, innerW, sliderH,
                    "位移 X", "px", -16.0F, 16.0F, curFrame.offsetX(), 0xFF55C2FF,
                    v -> this.updateCurrentBoneOffset(v, null, null));
            this.addBoneSlider(innerX, sliderStartY + (sliderH + sliderGap), innerW, sliderH,
                    "位移 Y", "px", -16.0F, 16.0F, curFrame.offsetY(), 0xFF45E6A8,
                    v -> this.updateCurrentBoneOffset(null, v, null));
            this.addBoneSlider(innerX, sliderStartY + (sliderH + sliderGap) * 2, innerW, sliderH,
                    "位移 Z", "px", -16.0F, 16.0F, curFrame.offsetZ(), 0xFFC084FC,
                    v -> this.updateCurrentBoneOffset(null, null, v));
            this.inspectorSlidersBottomY = sliderStartY + (sliderH + sliderGap) * 2 + sliderH;
            return;
        }

        boolean singleAxis = isSingleAxisBone(this.selectedBone);
        float rotXMin = resolveRotXMin(this.selectedBone);
        float rotXMax = resolveRotXMax(this.selectedBone);
        float rotYMin = resolveRotYMin(this.selectedBone);
        float rotYMax = resolveRotYMax(this.selectedBone);
        float rotZMin = resolveRotZMin(this.selectedBone);
        float rotZMax = resolveRotZMax(this.selectedBone);

        this.addBoneSlider(innerX, sliderStartY, innerW, sliderH,
                "俯仰 X", "°", rotXMin, rotXMax, curFrame.rotX(), 0xFFFF7A85,
                v -> this.updateCurrentBoneRot(v, null, null));

        if (!singleAxis) {
            this.addBoneSlider(innerX, sliderStartY + (sliderH + sliderGap), innerW, sliderH,
                    "偏航 Y", "°", rotYMin, rotYMax, curFrame.rotY(), 0xFF45E6A8,
                    v -> this.updateCurrentBoneRot(null, v, null));
            this.addBoneSlider(innerX, sliderStartY + (sliderH + sliderGap) * 2, innerW, sliderH,
                    "侧倾 Z", "°", rotZMin, rotZMax, curFrame.rotZ(), 0xFF55C2FF,
                    v -> this.updateCurrentBoneRot(null, null, v));
            this.inspectorSlidersBottomY = sliderStartY + (sliderH + sliderGap) * 2 + sliderH;
        } else {
            this.inspectorSlidersBottomY = sliderStartY + sliderH;
        }
    }

    private void addBoneSlider(int x, int y, int w, int h,
                               String label, String unit,
                               float min, float max, float initial,
                               int accentColor, Consumer<Float> onChanged) {
        StudioSlider slider = new StudioSlider(x, y, w, h, label, unit, min, max, initial, accentColor, onChanged);
        slider.setTooltip(Tooltip.create(Component.literal(
                label + "（范围 " + formatCompactNum(min) + " ~ " + formatCompactNum(max) + unit + "）\n左键拖拽调节 · 右键快速归零")));
        this.addRenderableWidget(slider);
    }

    // ==================== 5. 右栏下方 6 项姿态工具按钮（3 行 × 2 列） ====================
    private void buildRightToolWidgets() {
        int pad = this.compactTools ? 3 : 5;
        int headerH = this.compactTools ? 0 : 14;
        int rowGap = this.compactTools ? 2 : 4;
        int colGap = 3;
        int btnH = this.compactTools ? 14 : 18;
        int innerX = this.rightX + pad;
        int innerW = this.rightW - pad * 2;
        int colW = (innerW - colGap) / 2;
        int col2W = innerW - colW - colGap;
        int col2X = innerX + colW + colGap;

        int row0Y = this.toolCardY + pad + headerH;
        int row1Y = row0Y + btnH + rowGap;
        int row2Y = row1Y + btnH + rowGap;

        // 第 1 行：左右镜像 | 覆盖/叠加模式
        GiantessBoneSlot opposite = getOppositeLimbSlot(this.selectedBone);
        TerminalButton mirrorBtn = TerminalButton.of(
                innerX, row0Y, colW, btnH,
                Component.translatable("gtsandbox.gui.pose_studio.mirror"),
                btn -> this.mirrorSelectedBone(),
                opposite != null ? TerminalButton.Variant.ACCENT_AQUA : TerminalButton.Variant.OPTION,
                Tooltip.create(Component.literal(opposite != null
                        ? "将当前骨骼姿态镜像复制到 " + opposite.displayName() + "（自动翻转 Y/Z 符号）"
                        : "当前骨骼位于身体中轴，无左右对称骨骼"))
        );
        mirrorBtn.active = opposite != null;
        this.addRenderableWidget(mirrorBtn);

        boolean additive = this.blendMode == ActionClip.BlendMode.ADDITIVE;
        String blendText = col2W >= 62
                ? (additive ? "模式: 叠加" : "模式: 覆盖")
                : (additive ? "叠加模式" : "覆盖模式");
        this.addRenderableWidget(TerminalButton.of(
                col2X, row0Y, col2W, btnH,
                Component.literal(blendText),
                btn -> {
                    this.blendMode = additive ? ActionClip.BlendMode.OVERRIDE : ActionClip.BlendMode.ADDITIVE;
                    this.sendCurrentKeyframePreview(true);
                    this.rebuildWidgets();
                },
                additive ? TerminalButton.Variant.ACCENT_PURPLE : TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.literal("切换动作混合模式：覆盖（完全接管骨骼） / 叠加（在自然姿态上叠乘）"))
        ));

        // 第 2 行：冻结移动 | 即时定格
        this.addRenderableWidget(TerminalButton.of(
                innerX, row1Y, colW, btnH,
                Component.literal(this.frozen ? "冻结: 开" : "冻结: 关"),
                btn -> {
                    this.frozen = !this.frozen;
                    ModNetwork.CHANNEL.sendToServer(new PoseStudioPackets.C2SPoseStudioActionPacket(
                            this.giantessUuid, PoseStudioPackets.OP_SET_FROZEN, this.frozen, false, 0.0F, ""));
                    this.statusMessage = this.frozen ? "已冻结巨大娘移动与注视" : "已解除冻结";
                    this.rebuildWidgets();
                },
                this.frozen ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION,
                Tooltip.create(Component.literal("冻结巨大娘 AI 移动与自由转头，便于精准摆拍"))
        ));

        this.addRenderableWidget(TerminalButton.of(
                col2X, row1Y, col2W, btnH,
                Component.literal(this.snapMode ? "定格: 开" : "定格: 关"),
                btn -> {
                    this.snapMode = !this.snapMode;
                    this.statusMessage = this.snapMode ? "即时定格：拖拽立即贴合目标角度" : "平滑过渡：启用关节惯性过渡";
                    this.rebuildWidgets();
                },
                this.snapMode ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION,
                Tooltip.create(Component.literal("开启时跳过关节弹簧过渡立即定格，关闭时保留柔和阻尼过渡"))
        ));

        // 第 3 行：重置当前骨 | 重置全部姿态
        String resetBoneLabel = colW >= 62 ? "重置当前骨" : "重置此骨";
        this.addRenderableWidget(TerminalButton.of(
                innerX, row2Y, colW, btnH,
                Component.literal(resetBoneLabel),
                btn -> this.resetSelectedBone(),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.literal("清除当前关键帧中「" + this.selectedBone.displayName() + "」的姿态数据"))
        ));

        this.addRenderableWidget(TerminalButton.of(
                col2X, row2Y, col2W, btnH,
                Component.literal("重置全部"),
                btn -> this.resetAllBonesInCurrentKeyframe(),
                TerminalButton.Variant.DANGER,
                Tooltip.create(Component.literal("清空当前关键帧中全部骨骼的旋转与位移，恢复默认中立姿态"))
        ));
    }

    // ==================== 6. 底部独立时间轴与关键帧工具栏 ====================
    private void buildBottomDockWidgets() {
        int innerX = this.panelX + 6 + this.dockPad;
        int innerW = this.panelW - 12 - this.dockPad * 2;
        int row0Y = this.dockY + this.dockPad;
        int row1Y = row0Y + this.dockRowH + this.dockRowGap;
        int row2Y = row1Y + this.dockRowH + this.dockRowGap;

        // 第 1 行：独立时间轴 Tick 进度滑块（内嵌关键帧菱形/竖条标记）
        PoseKeyframe curKf = this.keyframes.get(this.currentKeyframeIndex);
        float maxTick = Math.max(1.0F, this.resolveTimelineMaxTick());
        float initialTick = Mth.clamp(this.currentPreviewTick, 0.0F, maxTick);
        String tlPrefix = innerW >= 340
                ? ("时间轴 · 第 " + (this.currentKeyframeIndex + 1) + "/" + this.keyframes.size() + " 帧")
                : ("帧 " + (this.currentKeyframeIndex + 1) + "/" + this.keyframes.size());

        this.timelineSlider = new StudioSlider(
                innerX, row0Y, innerW, this.dockRowH,
                tlPrefix, "t / " + Math.round(maxTick) + "t",
                0.0F, maxTick, initialTick, 0xFF45E6A8,
                this::onTimelineScrub
        );
        this.timelineSlider.setTimelineMarkers(this.keyframes, this.currentKeyframeIndex);
        this.timelineSlider.setTooltip(Tooltip.create(Component.literal(
                "拖拽时间轴实时预览完整动作插值（绿标为当前选中关键帧，蓝标为其余关键帧）")));
        this.addRenderableWidget(this.timelineSlider);

        // 第 2 行：6 项关键帧控制（上一帧 / 下一帧 / +关键帧 / -删帧 / 插值 / 循环）
        int kfGap = 3;
        int kfBtnW = (innerW - kfGap * 5) / 6;
        int kfLastW = innerW - (kfBtnW + kfGap) * 5;

        TerminalButton prevKfBtn = TerminalButton.of(
                innerX, row1Y, kfBtnW, this.dockRowH,
                Component.literal("上一帧"),
                btn -> this.selectKeyframe(this.currentKeyframeIndex - 1),
                TerminalButton.Variant.NORMAL
        );
        prevKfBtn.active = this.currentKeyframeIndex > 0;
        this.addRenderableWidget(prevKfBtn);

        TerminalButton nextKfBtn = TerminalButton.of(
                innerX + (kfBtnW + kfGap), row1Y, kfBtnW, this.dockRowH,
                Component.literal("下一帧"),
                btn -> this.selectKeyframe(this.currentKeyframeIndex + 1),
                TerminalButton.Variant.NORMAL
        );
        nextKfBtn.active = this.currentKeyframeIndex + 1 < this.keyframes.size();
        this.addRenderableWidget(nextKfBtn);

        this.addRenderableWidget(TerminalButton.of(
                innerX + (kfBtnW + kfGap) * 2, row1Y, kfBtnW, this.dockRowH,
                Component.literal("+关键帧"),
                btn -> this.addKeyframe(),
                TerminalButton.Variant.ACCENT_AQUA,
                Tooltip.create(Component.literal("复制当前帧姿态并在后续时刻追加新关键帧"))
        ));

        TerminalButton delKfBtn = TerminalButton.of(
                innerX + (kfBtnW + kfGap) * 3, row1Y, kfBtnW, this.dockRowH,
                Component.literal("-删帧"),
                btn -> this.removeCurrentKeyframe(),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.literal("删除当前选中的关键帧（至少保留 1 帧）"))
        );
        delKfBtn.active = this.keyframes.size() > 1;
        this.addRenderableWidget(delKfBtn);

        String easingShort = getEasingDisplayName(curKf.easing());
        String easingText = kfBtnW >= 54 ? ("插值: " + easingShort) : easingShort;
        this.addRenderableWidget(TerminalButton.of(
                innerX + (kfBtnW + kfGap) * 4, row1Y, kfBtnW, this.dockRowH,
                Component.literal(easingText),
                btn -> this.cycleEasing(),
                TerminalButton.Variant.OPTION,
                Tooltip.create(Component.literal(
                        "当前插值曲线: " + easingShort + " (" + curKf.easing() + ")\n点击切换：平滑 / 线性 / 缓入 / 缓出 / 阶梯"))
        ));

        this.addRenderableWidget(TerminalButton.of(
                innerX + (kfBtnW + kfGap) * 5, row1Y, kfLastW, this.dockRowH,
                Component.literal(this.loop ? "循环: 开" : "循环: 关"),
                btn -> {
                    this.loop = !this.loop;
                    this.fullClipSynced = false;
                    this.rebuildWidgets();
                },
                this.loop ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.OPTION,
                Tooltip.create(Component.literal("开启后多帧动作播放结束自动循环"))
        ));

        // 第 3 行：5 项主操作（播放/暂停 | 停止恢复 | 导入 JSON | 导出 JSON | 完成）
        int botGap = 3;
        int botW = (innerW - botGap * 4) / 5;
        int botLastW = innerW - (botW + botGap) * 4;

        String playLabel = this.timelinePlaying ? "暂停播放" : "播放";
        this.addRenderableWidget(TerminalButton.of(
                innerX, row2Y, botW, this.dockRowH,
                Component.literal(playLabel),
                btn -> this.togglePlayTimeline(),
                this.timelinePlaying ? TerminalButton.Variant.OPTION_ACTIVE : TerminalButton.Variant.ACCENT_AQUA,
                Tooltip.create(Component.literal("播放或暂停当前完整关键帧动作"))
        ));

        this.addRenderableWidget(TerminalButton.of(
                innerX + (botW + botGap), row2Y, botW, this.dockRowH,
                Component.literal("停止恢复"),
                btn -> this.stopAndRestoreGiantess(),
                TerminalButton.Variant.ACCENT_GOLD,
                Tooltip.create(Component.literal("停止当前动作并解除冻结，恢复巨大娘自然行为"))
        ));

        this.addRenderableWidget(TerminalButton.of(
                innerX + (botW + botGap) * 2, row2Y, botW, this.dockRowH,
                Component.literal("导入 JSON"),
                btn -> this.importLatestPoseJson(),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.literal("从 config/gtsandbox/poses/ 导入最新修改的动作 JSON"))
        ));

        this.addRenderableWidget(TerminalButton.of(
                innerX + (botW + botGap) * 3, row2Y, botW, this.dockRowH,
                Component.literal("导出 JSON"),
                btn -> this.exportPoseJson(),
                TerminalButton.Variant.NORMAL,
                Tooltip.create(Component.literal("将当前姿态/动作导出至 config/gtsandbox/poses/ 并注册到预设列表"))
        ));

        this.addRenderableWidget(TerminalButton.of(
                innerX + (botW + botGap) * 4, row2Y, botLastW, this.dockRowH,
                Component.translatable("gui.done"),
                btn -> this.onClose(),
                TerminalButton.Variant.NORMAL
        ));
    }

    // ==================== 编辑器业务与协议同步 ====================

    @Override
    public void tick() {
        super.tick();
        this.flushPendingNetworkUpdates(false);

        if (this.timelinePlaying) {
            int maxTick = this.resolveTimelineMaxTick();
            if (maxTick <= 0) {
                this.timelinePlaying = false;
            } else {
                this.currentPreviewTick += 1.0F;
                if (this.currentPreviewTick > maxTick) {
                    if (this.loop) {
                        this.currentPreviewTick = this.currentPreviewTick % maxTick;
                    } else {
                        this.currentPreviewTick = maxTick;
                        this.timelinePlaying = false;
                        this.rebuildWidgets();
                    }
                }
                if (this.timelineSlider != null) {
                    this.timelineSlider.setValueSilently(this.currentPreviewTick);
                }
            }
        }
    }

    private void flushPendingNetworkUpdates(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && (now - this.lastPreviewSendMs) < PREVIEW_SEND_INTERVAL_MS) {
            return;
        }
        if (this.pendingKeyframePreview) {
            this.pendingKeyframePreview = false;
            this.sendCurrentKeyframePreviewNow();
            this.lastPreviewSendMs = now;
        } else if (this.pendingSeekPreview) {
            this.pendingSeekPreview = false;
            this.sendSeekNow(this.pendingSeekTick);
            this.lastPreviewSendMs = now;
        }
    }

    private void onTimelineScrub(float tick) {
        this.currentPreviewTick = tick;
        if (this.timelinePlaying) {
            this.timelinePlaying = false;
            ModNetwork.CHANNEL.sendToServer(new PoseStudioPackets.C2SPoseStudioActionPacket(
                    this.giantessUuid, PoseStudioPackets.OP_PAUSE, false, false, 0.0F, ""));
        }
        long now = System.currentTimeMillis();
        if ((now - this.lastPreviewSendMs) >= PREVIEW_SEND_INTERVAL_MS) {
            this.pendingSeekPreview = false;
            this.sendSeekNow(tick);
            this.lastPreviewSendMs = now;
        } else {
            this.pendingSeekPreview = true;
            this.pendingSeekTick = tick;
        }
    }

    private void sendSeekNow(float tick) {
        if (!this.fullClipSynced) {
            ActionClip clip = this.buildCurrentClip();
            String json = ActionPackCodec.toJson(clip);
            ModNetwork.CHANNEL.sendToServer(new PoseStudioPackets.C2SPoseStudioActionPacket(
                    this.giantessUuid, PoseStudioPackets.OP_PLAY_JSON, this.snapMode, this.frozen, 0.0F, json));
            ModNetwork.CHANNEL.sendToServer(new PoseStudioPackets.C2SPoseStudioActionPacket(
                    this.giantessUuid, PoseStudioPackets.OP_PAUSE, false, false, 0.0F, ""));
            this.fullClipSynced = true;
        }
        ModNetwork.CHANNEL.sendToServer(new PoseStudioPackets.C2SPoseStudioActionPacket(
                this.giantessUuid, PoseStudioPackets.OP_SEEK, this.snapMode, false, tick, ""));
    }

    private void togglePlayTimeline() {
        if (this.timelinePlaying) {
            this.timelinePlaying = false;
            ModNetwork.CHANNEL.sendToServer(new PoseStudioPackets.C2SPoseStudioActionPacket(
                    this.giantessUuid, PoseStudioPackets.OP_PAUSE, false, false, 0.0F, ""));
            this.statusMessage = "已暂停播放";
            this.rebuildWidgets();
            return;
        }
        ActionClip clip = this.buildCurrentClip();
        String json = ActionPackCodec.toJson(clip);
        ModNetwork.CHANNEL.sendToServer(new PoseStudioPackets.C2SPoseStudioActionPacket(
                this.giantessUuid, PoseStudioPackets.OP_PLAY_JSON, this.snapMode, this.frozen, 0.0F, json));
        this.fullClipSynced = true;
        this.currentPreviewTick = 0.0F;
        if (clip.isStaticPose()) {
            this.timelinePlaying = false;
            this.statusMessage = "已应用静态姿态";
        } else {
            this.timelinePlaying = true;
            this.statusMessage = "正在播放: " + clip.displayName();
        }
        this.rebuildWidgets();
    }

    private void stopAndRestoreGiantess() {
        this.timelinePlaying = false;
        this.fullClipSynced = false;
        this.pendingKeyframePreview = false;
        this.pendingSeekPreview = false;
        ModNetwork.CHANNEL.sendToServer(new PoseStudioPackets.C2SPoseStudioActionPacket(
                this.giantessUuid, PoseStudioPackets.OP_STOP, false, true, 0.0F, ""));
        this.frozen = false;
        this.statusMessage = "已停止动作并恢复自然行为";
        this.rebuildWidgets();
    }

    private void selectPresetClip(ActionClip preset) {
        this.loadClipIntoEditor(preset);
        this.loadedPresetId = preset.id();
        ActionClip clip = this.buildCurrentClip();
        String json = ActionPackCodec.toJson(clip);
        ModNetwork.CHANNEL.sendToServer(new PoseStudioPackets.C2SPoseStudioActionPacket(
                this.giantessUuid, PoseStudioPackets.OP_PLAY_JSON, this.snapMode, this.frozen, 0.0F, json));
        this.fullClipSynced = true;
        this.timelinePlaying = !clip.isStaticPose();
        this.currentPreviewTick = 0.0F;
        this.statusMessage = "已载入预设: " + preset.displayName();
        this.rebuildWidgets();
    }

    private void loadClipIntoEditor(ActionClip loaded) {
        this.poseId = loaded.id();
        this.poseDisplayName = loaded.displayName();
        this.durationTicks = Math.max(0, loaded.durationTicks());
        this.loop = loaded.loop();
        this.blendMode = loaded.blendMode();
        this.frozen = loaded.freezeMovement();
        this.keyframes.clear();
        for (PoseKeyframe kf : loaded.keyframes()) {
            this.keyframes.add(new PoseKeyframe(kf.tick(), kf.easing(), new EnumMap<>(kf.bones())));
        }
        this.ensureKeyframesNonEmpty();
        this.currentKeyframeIndex = 0;
        this.currentPreviewTick = this.keyframes.get(0).tick();
        this.fullClipSynced = false;
    }

    private void selectKeyframe(int targetIndex) {
        int clamped = Mth.clamp(targetIndex, 0, this.keyframes.size() - 1);
        if (clamped == this.currentKeyframeIndex) {
            return;
        }
        this.currentKeyframeIndex = clamped;
        this.currentPreviewTick = this.keyframes.get(clamped).tick();
        this.timelinePlaying = false;
        this.sendCurrentKeyframePreview(true);
        this.rebuildWidgets();
    }

    private void ensureKeyframesNonEmpty() {
        if (this.keyframes.isEmpty()) {
            this.keyframes.add(new PoseKeyframe(0, "smoothstep", new EnumMap<>(GiantessBoneSlot.class)));
        }
        this.currentKeyframeIndex = Mth.clamp(this.currentKeyframeIndex, 0, this.keyframes.size() - 1);
    }

    private int resolveTimelineMaxTick() {
        int maxTick = this.durationTicks;
        for (PoseKeyframe kf : this.keyframes) {
            if (kf.tick() > maxTick) {
                maxTick = kf.tick();
            }
        }
        return Math.max(0, maxTick);
    }

    private void updateCurrentBoneRot(@Nullable Float rx, @Nullable Float ry, @Nullable Float rz) {
        PoseBoneFrame old = this.getOrCreateCurrentFrame(this.selectedBone);
        PoseBoneFrame updated = new PoseBoneFrame(
                rx != null ? rx : old.rotX(),
                ry != null ? ry : old.rotY(),
                rz != null ? rz : old.rotZ(),
                old.offsetX(),
                old.offsetY(),
                old.offsetZ(),
                1.0F,
                true,
                old.hasOffset()
        ).clamped();
        this.putCurrentFrame(this.selectedBone, updated);
        this.sendCurrentKeyframePreview(false);
    }

    private void updateCurrentBoneOffset(@Nullable Float ox, @Nullable Float oy, @Nullable Float oz) {
        PoseBoneFrame old = this.getOrCreateCurrentFrame(this.selectedBone);
        PoseBoneFrame updated = new PoseBoneFrame(
                old.rotX(),
                old.rotY(),
                old.rotZ(),
                ox != null ? ox : old.offsetX(),
                oy != null ? oy : old.offsetY(),
                oz != null ? oz : old.offsetZ(),
                1.0F,
                old.hasRot(),
                true
        ).clamped();
        this.putCurrentFrame(this.selectedBone, updated);
        this.sendCurrentKeyframePreview(false);
    }

    private void resetSelectedBone() {
        PoseKeyframe kf = this.keyframes.get(this.currentKeyframeIndex);
        EnumMap<GiantessBoneSlot, PoseBoneFrame> map = new EnumMap<>(GiantessBoneSlot.class);
        map.putAll(kf.bones());
        map.remove(this.selectedBone);
        this.keyframes.set(this.currentKeyframeIndex, new PoseKeyframe(kf.tick(), kf.easing(), map));
        this.statusMessage = "已重置 " + this.selectedBone.displayName();
        this.sendCurrentKeyframePreview(true);
        this.rebuildWidgets();
    }

    private void resetAllBonesInCurrentKeyframe() {
        PoseKeyframe kf = this.keyframes.get(this.currentKeyframeIndex);
        this.keyframes.set(this.currentKeyframeIndex,
                new PoseKeyframe(kf.tick(), kf.easing(), new EnumMap<>(GiantessBoneSlot.class)));
        this.statusMessage = "已重置当前帧全部骨骼姿态";
        this.sendCurrentKeyframePreview(true);
        this.rebuildWidgets();
    }

    private void mirrorSelectedBone() {
        GiantessBoneSlot opposite = getOppositeLimbSlot(this.selectedBone);
        if (opposite == null) {
            this.statusMessage = "当前骨骼无左右对称项";
            return;
        }
        PoseBoneFrame src = this.getOrCreateCurrentFrame(this.selectedBone);
        PoseBoneFrame mirrored = new PoseBoneFrame(
                src.rotX(), -src.rotY(), -src.rotZ(),
                -src.offsetX(), src.offsetY(), src.offsetZ(),
                src.weight(), src.hasRot(), src.hasOffset()
        ).clamped();
        this.putCurrentFrame(opposite, mirrored);
        this.statusMessage = "已镜像至 " + opposite.displayName();
        this.sendCurrentKeyframePreview(true);
    }

    private void addKeyframe() {
        PoseKeyframe cur = this.keyframes.get(this.currentKeyframeIndex);
        int newTick = cur.tick() + 10;
        if (newTick > this.durationTicks) {
            this.durationTicks = Math.max(this.durationTicks + 20, newTick);
        }
        while (this.hasKeyframeAtTick(newTick)) {
            newTick += 5;
            if (newTick > this.durationTicks) {
                this.durationTicks = newTick;
            }
        }
        EnumMap<GiantessBoneSlot, PoseBoneFrame> copy = new EnumMap<>(GiantessBoneSlot.class);
        copy.putAll(cur.bones());
        PoseKeyframe added = new PoseKeyframe(newTick, cur.easing(), copy);
        this.keyframes.add(added);
        this.keyframes.sort(Comparator.comparingInt(PoseKeyframe::tick));
        this.currentKeyframeIndex = this.keyframes.indexOf(added);
        this.currentPreviewTick = added.tick();
        this.fullClipSynced = false;
        this.timelinePlaying = false;
        this.statusMessage = "已新增关键帧 (Tick " + added.tick() + ")";
        this.sendCurrentKeyframePreview(true);
        this.rebuildWidgets();
    }

    private boolean hasKeyframeAtTick(int tick) {
        for (PoseKeyframe kf : this.keyframes) {
            if (kf.tick() == tick) {
                return true;
            }
        }
        return false;
    }

    private void removeCurrentKeyframe() {
        if (this.keyframes.size() <= 1) {
            this.statusMessage = "至少保留 1 个关键帧";
            return;
        }
        this.keyframes.remove(this.currentKeyframeIndex);
        this.currentKeyframeIndex = Mth.clamp(this.currentKeyframeIndex, 0, this.keyframes.size() - 1);
        this.currentPreviewTick = this.keyframes.get(this.currentKeyframeIndex).tick();
        this.fullClipSynced = false;
        this.timelinePlaying = false;
        this.statusMessage = "已删除关键帧，剩余 " + this.keyframes.size() + " 帧";
        this.sendCurrentKeyframePreview(true);
        this.rebuildWidgets();
    }

    private void cycleEasing() {
        PoseKeyframe cur = this.keyframes.get(this.currentKeyframeIndex);
        int idx = 0;
        for (int i = 0; i < EASINGS.length; i++) {
            if (EASINGS[i].equals(cur.easing())) {
                idx = i;
                break;
            }
        }
        String nextEasing = EASINGS[(idx + 1) % EASINGS.length];
        this.keyframes.set(this.currentKeyframeIndex, new PoseKeyframe(cur.tick(), nextEasing, cur.bones()));
        this.fullClipSynced = false;
        this.statusMessage = "插值曲线: " + getEasingDisplayName(nextEasing) + " (" + nextEasing + ")";
        this.sendCurrentKeyframePreview(true);
        this.rebuildWidgets();
    }

    private ActionClip buildCurrentClip() {
        int maxKfTick = 0;
        for (PoseKeyframe kf : this.keyframes) {
            if (kf.tick() > maxKfTick) {
                maxKfTick = kf.tick();
            }
        }
        int dur = this.keyframes.size() <= 1 ? 0 : Math.max(this.durationTicks, maxKfTick);
        String safeId = ActionClipCatalog.isBuiltinId(this.poseId)
                ? "local:" + this.poseId.substring(ActionClipCatalog.BUILTIN_PREFIX.length()) + "_edit"
                : this.poseId;
        return new ActionClip(
                safeId,
                ActionClip.CURRENT_VERSION,
                this.poseDisplayName,
                dur,
                this.loop,
                this.blendMode,
                this.frozen,
                this.frozen,
                6,
                6,
                this.keyframes,
                new JsonArray(),
                new JsonArray()
        );
    }

    private void sendCurrentKeyframePreview(boolean immediate) {
        this.fullClipSynced = false;
        this.timelinePlaying = false;
        this.currentPreviewTick = this.keyframes.get(this.currentKeyframeIndex).tick();
        if (this.timelineSlider != null) {
            this.timelineSlider.setValueSilently(this.currentPreviewTick);
        }
        long now = System.currentTimeMillis();
        if (immediate || (now - this.lastPreviewSendMs) >= PREVIEW_SEND_INTERVAL_MS) {
            this.pendingKeyframePreview = false;
            this.sendCurrentKeyframePreviewNow();
            this.lastPreviewSendMs = now;
        } else {
            this.pendingKeyframePreview = true;
        }
    }

    private void sendCurrentKeyframePreviewNow() {
        PoseKeyframe curKf = this.keyframes.get(this.currentKeyframeIndex);
        ActionClip clip = new ActionClip(
                this.poseId,
                ActionClip.CURRENT_VERSION,
                "Pose Studio 实时预览",
                0,
                false,
                this.blendMode,
                this.frozen,
                this.frozen,
                6,
                6,
                List.of(new PoseKeyframe(0, curKf.easing(), curKf.bones())),
                new JsonArray(),
                new JsonArray()
        );
        String json = ActionPackCodec.toJson(clip);
        ModNetwork.CHANNEL.sendToServer(new PoseStudioPackets.C2SPoseStudioActionPacket(
                this.giantessUuid,
                PoseStudioPackets.OP_PLAY_JSON,
                this.snapMode,
                this.frozen,
                0.0F,
                json
        ));
    }

    private void exportPoseJson() {
        try {
            Path dir = FMLPaths.CONFIGDIR.get().resolve("gtsandbox").resolve("poses");
            Files.createDirectories(dir);
            String fileName = "studio_pose_" + System.currentTimeMillis() + ".json";
            Path target = dir.resolve(fileName);
            ActionClip clip = this.buildCurrentClip();
            Files.writeString(target, ActionPackCodec.toJson(clip), StandardCharsets.UTF_8);
            ActionClipCatalog.register(clip);
            this.refreshPresetCache();
            this.statusMessage = "已导出: " + fileName;
            this.rebuildWidgets();
        } catch (Exception ex) {
            LOGGER.warn("[GTSandbox][PoseStudio] 导出 JSON 失败: {}", ex.getMessage());
            this.statusMessage = "导出失败，请查看日志";
        }
    }

    private void importLatestPoseJson() {
        try {
            Path dir = FMLPaths.CONFIGDIR.get().resolve("gtsandbox").resolve("poses");
            if (!Files.isDirectory(dir)) {
                this.statusMessage = "未找到 poses 目录";
                return;
            }
            Path latest;
            try (Stream<Path> stream = Files.list(dir)) {
                latest = stream
                        .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                        .max(Comparator.comparingLong(p -> p.toFile().lastModified()))
                        .orElse(null);
            }
            if (latest == null) {
                this.statusMessage = "目录内无 .json 文件";
                return;
            }
            String json = Files.readString(latest, StandardCharsets.UTF_8);
            ActionClip loaded = ActionPackCodec.fromJson(json);
            if (loaded == null) {
                this.statusMessage = "JSON 格式无效";
                return;
            }
            this.loadClipIntoEditor(loaded);
            if (!ActionClipCatalog.isBuiltinId(loaded.id())) {
                ActionClipCatalog.register(loaded);
            }
            this.refreshPresetCache();
            this.loadedPresetId = loaded.id();
            ActionClip clip = this.buildCurrentClip();
            ModNetwork.CHANNEL.sendToServer(new PoseStudioPackets.C2SPoseStudioActionPacket(
                    this.giantessUuid, PoseStudioPackets.OP_PLAY_JSON,
                    this.snapMode, this.frozen, 0.0F, ActionPackCodec.toJson(clip)));
            this.fullClipSynced = true;
            this.timelinePlaying = !clip.isStaticPose();
            this.statusMessage = "已导入: " + latest.getFileName();
            this.rebuildWidgets();
        } catch (Exception ex) {
            LOGGER.warn("[GTSandbox][PoseStudio] 导入 JSON 失败: {}", ex.getMessage());
            this.statusMessage = "导入失败，请查看日志";
        }
    }

    private PoseBoneFrame getOrCreateCurrentFrame(GiantessBoneSlot slot) {
        Map<GiantessBoneSlot, PoseBoneFrame> map = this.keyframes.get(this.currentKeyframeIndex).bones();
        return map.getOrDefault(slot, new PoseBoneFrame(0, 0, 0, 0, 0, 0, 1.0F, false, false));
    }

    private void putCurrentFrame(GiantessBoneSlot slot, PoseBoneFrame frame) {
        PoseKeyframe kf = this.keyframes.get(this.currentKeyframeIndex);
        EnumMap<GiantessBoneSlot, PoseBoneFrame> map = new EnumMap<>(GiantessBoneSlot.class);
        map.putAll(kf.bones());
        map.put(slot, frame);
        this.keyframes.set(this.currentKeyframeIndex, new PoseKeyframe(kf.tick(), kf.easing(), map));
    }

    // ==================== 左侧滚动列表几何与滚动条计算 ====================

    private int computeActiveContentHeight() {
        if (this.leftTab == LEFT_TAB_BONES) {
            int total = 2;
            for (BoneListEntry entry : BONE_ENTRIES) {
                total += (entry.isHeader() ? this.boneHeaderRowH : this.boneItemRowH) + 2;
            }
            return total;
        }
        return Math.max(10, 2 + this.cachedPresets.size() * (this.presetItemRowH + 2));
    }

    private int getActiveScrollPx() {
        return this.leftTab == LEFT_TAB_BONES ? this.boneScrollPx : this.presetScrollPx;
    }

    private void setActiveScrollPx(int px) {
        int maxScroll = Math.max(0, this.computeActiveContentHeight() - this.listAreaH);
        int clamped = Mth.clamp(px, 0, maxScroll);
        if (this.leftTab == LEFT_TAB_BONES) {
            this.boneScrollPx = clamped;
        } else {
            this.presetScrollPx = clamped;
        }
        this.updateScrollbarMetrics();
    }

    private void clampActiveListScroll() {
        this.setActiveScrollPx(this.getActiveScrollPx());
    }

    private void updateScrollbarMetrics() {
        this.scrollTrackW = 4;
        this.scrollTrackX = this.leftX + this.leftW - this.scrollTrackW - 2;
        this.scrollTrackY = this.listAreaY + 2;
        this.scrollTrackH = Math.max(16, this.listAreaH - 4);

        int contentH = this.computeActiveContentHeight();
        if (contentH <= this.listAreaH) {
            this.scrollThumbH = this.scrollTrackH;
            this.scrollThumbY = this.scrollTrackY;
            return;
        }
        float ratio = this.listAreaH / (float) contentH;
        this.scrollThumbH = Math.max(16, Math.round(this.scrollTrackH * ratio));
        int maxScroll = Math.max(1, contentH - this.listAreaH);
        int travel = Math.max(1, this.scrollTrackH - this.scrollThumbH);
        this.scrollThumbY = this.scrollTrackY + Math.round(travel * (this.getActiveScrollPx() / (float) maxScroll));
    }

    private boolean hasActiveScrollbar() {
        return this.computeActiveContentHeight() > this.listAreaH;
    }

    private boolean isInsideLeftList(double mouseX, double mouseY) {
        return mouseX >= this.leftX && mouseX <= this.leftX + this.leftW
                && mouseY >= this.listAreaY && mouseY <= this.listAreaY + this.listAreaH;
    }

    private boolean isInsideScrollbar(double mouseX, double mouseY) {
        return this.hasActiveScrollbar()
                && mouseX >= this.scrollTrackX - 2 && mouseX <= this.scrollTrackX + this.scrollTrackW + 2
                && mouseY >= this.scrollTrackY && mouseY <= this.scrollTrackY + this.scrollTrackH;
    }

    private boolean isInsideStage(double mouseX, double mouseY) {
        if (this.transparentBg) {
            return false;
        }
        if (this.resetCameraBtn != null && this.resetCameraBtn.isMouseOver(mouseX, mouseY)) {
            return false;
        }
        return mouseX >= this.stageX && mouseX <= this.stageX + this.stageW
                && mouseY >= this.stageY && mouseY <= this.stageY + this.stageH;
    }

    // ==================== 鼠标与键盘交互 ====================

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // 1. 左侧滚动条拖拽
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && this.isInsideScrollbar(mouseX, mouseY)) {
            if (mouseY >= this.scrollThumbY && mouseY <= this.scrollThumbY + this.scrollThumbH) {
                this.scrollbarDragOffsetY = (int) mouseY - this.scrollThumbY;
            } else {
                this.scrollbarDragOffsetY = this.scrollThumbH / 2;
                this.dragScrollbarTo(mouseY);
            }
            this.draggingScrollbar = true;
            return true;
        }

        // 2. 左侧列表条目点选
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && this.isInsideLeftList(mouseX, mouseY)) {
            if (this.handleLeftListClick(mouseX, mouseY)) {
                return true;
            }
        }

        // 3. 中栏 3D 视口拖拽旋转 / 右键上下平移
        if (this.isInsideStage(mouseX, mouseY)) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                this.draggingRotate = true;
                return true;
            }
            if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                this.draggingPan = true;
                return true;
            }
        }

        // 4. 右键点击骨骼滑块快速归零
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            for (var child : this.children()) {
                if (child instanceof StudioSlider slider && slider != this.timelineSlider
                        && slider.isMouseOver(mouseX, mouseY)) {
                    slider.resetToZero();
                    this.flushPendingNetworkUpdates(true);
                    return true;
                }
            }
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    private boolean handleLeftListClick(double mouseX, double mouseY) {
        int contentRight = this.hasActiveScrollbar() ? (this.scrollTrackX - 2) : (this.leftX + this.leftW - 2);
        if (mouseX < this.leftX + 2 || mouseX > contentRight) {
            return false;
        }
        int relY = (int) mouseY - this.listAreaY + this.getActiveScrollPx();
        int curY = 2;

        if (this.leftTab == LEFT_TAB_BONES) {
            for (BoneListEntry entry : BONE_ENTRIES) {
                int rowH = entry.isHeader() ? this.boneHeaderRowH : this.boneItemRowH;
                if (relY >= curY && relY < curY + rowH) {
                    if (!entry.isHeader() && entry.slot() != null) {
                        this.selectedBone = entry.slot();
                        if (this.selectedBone != GiantessBoneSlot.PELVIS) {
                            this.pelvisOffsetMode = false;
                        }
                        this.rebuildWidgets();
                        return true;
                    }
                    return false;
                }
                curY += rowH + 2;
            }
            return false;
        }

        for (ActionClip clip : this.cachedPresets) {
            if (relY >= curY && relY < curY + this.presetItemRowH) {
                this.selectPresetClip(clip);
                return true;
            }
            curY += this.presetItemRowH + 2;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (this.draggingScrollbar && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            this.dragScrollbarTo(mouseY);
            return true;
        }
        if (this.draggingRotate && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            this.previewYaw = Mth.wrapDegrees(this.previewYaw + (float) dragX * 1.35F);
            this.previewPitch = Mth.clamp(this.previewPitch + (float) dragY * 0.65F, -35.0F, 35.0F);
            return true;
        }
        if (this.draggingPan && button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            float limit = Math.max(24.0F, this.stageH * 0.45F);
            this.previewPanY = Mth.clamp(this.previewPanY + (float) dragY, -limit, limit);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    private void dragScrollbarTo(double mouseY) {
        int contentH = this.computeActiveContentHeight();
        int maxScroll = Math.max(0, contentH - this.listAreaH);
        int travel = Math.max(1, this.scrollTrackH - this.scrollThumbH);
        float ratio = Mth.clamp(((float) mouseY - this.scrollbarDragOffsetY - this.scrollTrackY) / (float) travel,
                0.0F, 1.0F);
        this.setActiveScrollPx(Math.round(ratio * maxScroll));
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            this.draggingScrollbar = false;
            this.draggingRotate = false;
            this.flushPendingNetworkUpdates(true);
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            this.draggingPan = false;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (Math.abs(delta) > 0.0D) {
            if (this.isInsideLeftList(mouseX, mouseY)) {
                int step = this.leftTab == LEFT_TAB_BONES ? (this.boneItemRowH + 2) : (this.presetItemRowH + 2);
                this.setActiveScrollPx(this.getActiveScrollPx() - (int) Math.signum(delta) * step * 2);
                return true;
            }
            if (this.isInsideStage(mouseX, mouseY)) {
                this.previewZoom = Mth.clamp(this.previewZoom + (float) delta * 0.14F, 0.55F, 2.60F);
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_LEFT_BRACKET) {
            this.selectKeyframe(this.currentKeyframeIndex - 1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_RIGHT_BRACKET) {
            this.selectKeyframe(this.currentKeyframeIndex + 1);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    // ==================== 渲染 ====================

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (!this.transparentBg) {
            this.renderBackground(graphics);
        }

        // 1. 外框与顶栏（透明背景下采用半透明玻璃底板，保留清晰可读性）
        int shellBg = this.transparentBg ? 0xA8111622 : 0xF0111622;
        int headerBg = this.transparentBg ? 0xCC171E2E : 0xFF171E2E;
        int dockBg = this.transparentBg ? 0xBE141B29 : 0xE6141B29;

        if (this.transparentBg) {
            // 透明模式下仅填充顶栏、左栏、右栏与底栏，将中栏完全留透给真实世界
            graphics.fill(this.panelX, this.panelY, this.panelX + this.panelW, this.panelY + TITLE_BAR_H, headerBg);
            graphics.fill(this.leftX - 2, this.bodyY - 2, this.leftX + this.leftW + 2, this.bodyY + this.bodyH + 2, shellBg);
            graphics.fill(this.rightX - 2, this.bodyY - 2, this.rightX + this.rightW + 2, this.bodyY + this.bodyH + 2, shellBg);
            graphics.fill(this.panelX, this.dockY - 2, this.panelX + this.panelW, this.panelY + this.panelH, dockBg);
            graphics.renderOutline(this.panelX, this.panelY, this.panelW, this.panelH, 0x993E4F70);
        } else {
            graphics.fill(this.panelX, this.panelY, this.panelX + this.panelW, this.panelY + this.panelH, shellBg);
            graphics.renderOutline(this.panelX, this.panelY, this.panelW, this.panelH, 0xFF3A4968);
            graphics.fill(this.panelX + 1, this.panelY + 1, this.panelX + this.panelW - 1, this.panelY + TITLE_BAR_H, headerBg);
            graphics.fill(this.panelX + 6, this.dockY, this.panelX + this.panelW - 6, this.dockY + this.dockH, dockBg);
        }

        // 顶栏底边与底栏独立分隔线
        graphics.fill(this.panelX + 1, this.panelY + TITLE_BAR_H, this.panelX + this.panelW - 1,
                this.panelY + TITLE_BAR_H + 1, 0xFF2E3B57);
        int dividerY = this.dockY - Math.max(2, this.dockGap / 2);
        graphics.fill(this.panelX + 6, dividerY, this.panelX + this.panelW - 6, dividerY + 1, 0xCC354566);
        graphics.renderOutline(this.panelX + 6, this.dockY, this.panelW - 12, this.dockH, 0xFF2E3B57);

        // 2. 顶栏标题与状态反馈（严格裁剪至右侧按钮左缘之前，绝不重叠）
        this.renderHeaderTitle(graphics);

        // 3. 左栏：骨骼 / 预设滚动列表
        this.renderLeftScrollPanel(graphics, mouseX, mouseY);

        // 4. 中栏：实时 3D 巨大娘预览视口（或透明实景取景框）
        this.renderCenterStage(graphics, partialTick);

        // 5. 右栏：当前骨骼调节卡与工具卡底板
        this.renderRightCards(graphics);

        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void renderHeaderTitle(GuiGraphics graphics) {
        int clipRight = Math.max(this.panelX + 24, this.headerBtnLeftX - 6);
        graphics.enableScissor(this.panelX + 1, this.panelY + 1, clipRight, this.panelY + TITLE_BAR_H);
        try {
            graphics.fill(this.panelX + 7, this.panelY + 7, this.panelX + 9, this.panelY + 15, 0xFF55C2FF);
            String titleStr = this.panelW >= 460 ? this.title.getString() : "Pose Studio";
            Component titleComp = UiIcons.label(UiIcons.POSTURE, ChatFormatting.AQUA, titleStr, ChatFormatting.WHITE);
            int titleX = this.panelX + 13;
            graphics.drawString(this.font, titleComp, titleX, this.panelY + 7, 0xFFFFFF);

            int afterTitleX = titleX + this.font.width(titleComp) + 8;
            int availStatusW = clipRight - afterTitleX - 2;
            if (availStatusW >= 40) {
                String info = !this.statusMessage.isEmpty()
                        ? this.statusMessage
                        : ("作品: " + this.poseDisplayName);
                String clipped = this.font.width(info) <= availStatusW
                        ? info
                        : this.font.plainSubstrByWidth(info, Math.max(16, availStatusW - 8)) + "…";
                int color = !this.statusMessage.isEmpty() ? 0xFF8CD6FF : 0xFF8E9BB5;
                graphics.drawString(this.font, clipped, afterTitleX, this.panelY + 7, color);
            }
        } finally {
            graphics.disableScissor();
        }
    }

    private void renderLeftScrollPanel(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = this.leftX;
        int y = this.listAreaY;
        int w = this.leftW;
        int h = this.listAreaH;

        graphics.fill(x, y, x + w, y + h, this.transparentBg ? 0x99131927 : 0xCC131927);
        graphics.renderOutline(x, y, w, h, 0xFF2B3854);

        boolean hasScroll = this.hasActiveScrollbar();
        int itemX = x + 3;
        int itemW = hasScroll ? (w - this.scrollTrackW - 8) : (w - 6);
        int scrollPx = this.getActiveScrollPx();
        Map<GiantessBoneSlot, PoseBoneFrame> curBones = this.keyframes.get(this.currentKeyframeIndex).bones();

        graphics.enableScissor(x + 1, y + 1, x + w - 1, y + h - 1);
        try {
            int drawY = y + 2 - scrollPx;
            if (this.leftTab == LEFT_TAB_BONES) {
                for (BoneListEntry entry : BONE_ENTRIES) {
                    int rowH = entry.isHeader() ? this.boneHeaderRowH : this.boneItemRowH;
                    if (drawY + rowH >= y && drawY <= y + h) {
                        if (entry.isHeader()) {
                            int midY = drawY + rowH / 2;
                            String label = entry.headerTitle();
                            int lw = this.font.width(label);
                            graphics.drawString(this.font, label, itemX + 2, drawY + (rowH - 8) / 2, 0xFF7B8CA8, false);
                            int lineStart = itemX + lw + 6;
                            if (lineStart < itemX + itemW - 2) {
                                graphics.fill(lineStart, midY, itemX + itemW - 1, midY + 1, 0x55364666);
                            }
                        } else if (entry.slot() != null) {
                            GiantessBoneSlot slot = entry.slot();
                            boolean selected = slot == this.selectedBone;
                            boolean hovered = !this.draggingScrollbar
                                    && mouseX >= itemX && mouseX <= itemX + itemW
                                    && mouseY >= Math.max(y, drawY) && mouseY <= Math.min(y + h, drawY + rowH);
                            boolean modified = isBoneModified(curBones.get(slot));

                            int bg = selected
                                    ? (hovered ? 0xFF243F40 : 0xFF1C3337)
                                    : (hovered ? 0xCC243048 : 0x701A2233);
                            int border = selected
                                    ? 0xFF45E6A8
                                    : (hovered ? 0xFF546E9E : 0x552B3854);
                            graphics.fill(itemX, drawY, itemX + itemW, drawY + rowH, bg);
                            graphics.renderOutline(itemX, drawY, itemW, rowH, border);
                            if (selected) {
                                graphics.fill(itemX, drawY + 1, itemX + 2, drawY + rowH - 1, 0xFF45E6A8);
                            }

                            String boneName = I18n.get(slot.getTranslationKey());
                            int maxTextW = Math.max(16, itemW - (modified ? 16 : 9));
                            String clipped = this.font.width(boneName) <= maxTextW
                                    ? boneName
                                    : this.font.plainSubstrByWidth(boneName, maxTextW);
                            int textColor = selected ? 0xFFFFFFFF : (hovered ? 0xFFE8EEF8 : 0xFFB8C4DC);
                            graphics.drawString(this.font, clipped, itemX + 6, drawY + (rowH - 8) / 2, textColor, false);

                            if (modified) {
                                int dotX = itemX + itemW - 7;
                                int dotY = drawY + rowH / 2 - 2;
                                graphics.fill(dotX, dotY, dotX + 4, dotY + 4, 0xFF55C2FF);
                            }
                        }
                    }
                    drawY += rowH + 2;
                }
            } else {
                if (this.cachedPresets.isEmpty()) {
                    graphics.drawCenteredString(this.font, "暂无动作预设", x + w / 2, y + h / 2 - 4, 0xFF7D89A0);
                } else {
                    for (ActionClip clip : this.cachedPresets) {
                        int rowH = this.presetItemRowH;
                        if (drawY + rowH >= y && drawY <= y + h) {
                            boolean selected = clip.id().equals(this.loadedPresetId);
                            boolean hovered = !this.draggingScrollbar
                                    && mouseX >= itemX && mouseX <= itemX + itemW
                                    && mouseY >= Math.max(y, drawY) && mouseY <= Math.min(y + h, drawY + rowH);

                            int bg = selected
                                    ? (hovered ? 0xFF243F40 : 0xFF1C3337)
                                    : (hovered ? 0xCC243048 : 0x801A2233);
                            int border = selected
                                    ? 0xFF45E6A8
                                    : (hovered ? 0xFF546E9E : 0x602B3854);
                            graphics.fill(itemX, drawY, itemX + itemW, drawY + rowH, bg);
                            graphics.renderOutline(itemX, drawY, itemW, rowH, border);
                            if (selected) {
                                graphics.fill(itemX, drawY + 1, itemX + 2, drawY + rowH - 1, 0xFF45E6A8);
                            }

                            String name = clip.displayName();
                            int maxNameW = Math.max(16, itemW - 10);
                            String clippedName = this.font.width(name) <= maxNameW
                                    ? name
                                    : this.font.plainSubstrByWidth(name, Math.max(8, maxNameW - 7)) + "…";
                            graphics.drawString(this.font, clippedName, itemX + 6, drawY + 3,
                                    selected ? 0xFFFFFFFF : 0xFFE4ECF8, false);

                            String sourceTag;
                            int tagColor;
                            if (ActionClipCatalog.isBuiltinId(clip.id())) {
                                sourceTag = "内置";
                                tagColor = 0xFF66D4FF;
                            } else if (clip.id().startsWith("ext:")) {
                                sourceTag = "扩展";
                                tagColor = 0xFFD08CFF;
                            } else {
                                sourceTag = "本地";
                                tagColor = 0xFFFFC14D;
                            }
                            String meta = clip.isStaticPose()
                                    ? "静态"
                                    : (clip.keyframes().size() + "帧 · " + clip.durationTicks() + "t");
                            int line2Y = drawY + rowH - 10;
                            graphics.drawString(this.font, sourceTag, itemX + 6, line2Y, tagColor, false);
                            int metaX = itemX + 6 + this.font.width(sourceTag) + 5;
                            int maxMetaW = Math.max(12, itemX + itemW - metaX - 3);
                            graphics.drawString(this.font, this.font.plainSubstrByWidth(meta, maxMetaW),
                                    metaX, line2Y, 0xFF8C9AB5, false);
                        }
                        drawY += rowH + 2;
                    }
                }
            }
        } finally {
            graphics.disableScissor();
        }

        // 右侧滚动条
        if (hasScroll) {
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

    private void renderCenterStage(GuiGraphics graphics, float partialTick) {
        int x = this.stageX;
        int y = this.stageY;
        int w = this.stageW;
        int h = this.stageH;

        if (this.transparentBg) {
            // 透明实景透视模式：仅绘四角落准星取景框与轻量底部提示，不遮挡世界中的巨大娘
            int corner = 10;
            int lineColor = 0xAA55C2FF;
            graphics.fill(x, y, x + corner, y + 1, lineColor);
            graphics.fill(x, y, x + 1, y + corner, lineColor);
            graphics.fill(x + w - corner, y, x + w, y + 1, lineColor);
            graphics.fill(x + w - 1, y, x + w, y + corner, lineColor);
            graphics.fill(x, y + h - 1, x + corner, y + h, lineColor);
            graphics.fill(x, y + h - corner, x + 1, y + h, lineColor);
            graphics.fill(x + w - corner, y + h - 1, x + w, y + h, lineColor);
            graphics.fill(x + w - 1, y + h - corner, x + w, y + h, lineColor);

            String hint = w >= 170 ? "实景透视模式 · 关闭「透明背景」恢复 3D 展台" : "实景透视模式";
            int pillW = Math.min(w - 10, this.font.width(hint) + 12);
            int pillX = x + (w - pillW) / 2;
            int pillY = y + h - 18;
            graphics.fill(pillX, pillY, pillX + pillW, pillY + 13, 0x99101624);
            graphics.renderOutline(pillX, pillY, pillW, 13, 0x8055C2FF);
            graphics.drawCenteredString(this.font, this.font.plainSubstrByWidth(hint, pillW - 6),
                    x + w / 2, pillY + 3, 0xFFD4E6FF);
            return;
        }

        // 展台深色科技渐变底板与边框
        graphics.fillGradient(x, y, x + w, y + h, 0xCC162036, 0xE60D1320);
        graphics.renderOutline(x, y, w, h, 0xFF3E547C);

        // 底部柔和全息圆台光环
        int floorY = y + h - 18;
        graphics.fill(x + 12, floorY, x + w - 12, floorY + 1, 0x2655C2FF);
        graphics.fill(x + 24, floorY - 2, x + w - 24, floorY, 0x4555C2FF);
        graphics.fill(x + 38, floorY + 1, x + w - 38, floorY + 3, 0x2845E6A8);

        GiantessDummyEntity liveEntity = this.findClientGiantess(this.giantessUuid);
        if (liveEntity != null) {
            this.renderGiantessPreview(graphics, liveEntity, x + 1, y + 18, w - 2, h - 32, partialTick);
        } else {
            graphics.drawCenteredString(this.font, "目标实体不在渲染范围", x + w / 2, y + h / 2 - 8, 0xFFFFC14D);
            graphics.drawCenteredString(this.font,
                    this.font.plainSubstrByWidth("请靠近目标以查看实时 3D 预览", w - 12),
                    x + w / 2, y + h / 2 + 5, 0xFF8C9AB5);
        }

        // 顶部左侧状态标牌（实体名称 + 播放/冻结实时指示点）
        int statusDotColor = this.timelinePlaying ? 0xFF45E6A8 : (this.frozen ? 0xFFFFC14D : 0xFF7D8BA6);
        graphics.fill(x + 6, y + 7, x + 10, y + 11, statusDotColor);
        int maxTitleW = Math.max(24, (this.resetCameraBtn != null ? this.resetCameraBtn.getX() - x - 18 : w - 18));
        String stageTitle;
        if (liveEntity != null) {
            String entityName = liveEntity.getDisplayName().getString();
            stageTitle = String.format(Locale.ROOT, "%s · %.1fx", entityName, liveEntity.getGiantessScale());
        } else {
            stageTitle = "3D 实时预览";
        }
        graphics.drawString(this.font, this.font.plainSubstrByWidth(stageTitle, maxTitleW),
                x + 14, y + 6, 0xFFE6EEF8, false);

        // 底部交互提示与缩放倍率
        String zoomStr = String.format(Locale.ROOT, "%.1fx", this.previewZoom);
        String tip = w >= 186 ? "左键旋转 · 滚轮缩放 · 右键移镜" : "左键旋转 · 滚轮缩放";
        int zoomW = this.font.width(zoomStr);
        int tipMaxW = Math.max(20, w - zoomW - 18);
        graphics.drawString(this.font, this.font.plainSubstrByWidth(tip, tipMaxW),
                x + 6, y + h - 11, 0xFF7F8FA8, false);
        graphics.drawString(this.font, zoomStr, x + w - zoomW - 6, y + h - 11, 0xFF66D4FF, false);
    }

    /**
     * 在裁剪框内实时渲染目标巨大娘实体（支持旋转、俯仰、滚轮缩放与上下平移，且不破坏世界中的实体朝向）。
     */
    private void renderGiantessPreview(GuiGraphics graphics, GiantessDummyEntity entity,
                                       int boxX, int boxY, int boxW, int boxH, float partialTick) {
        Minecraft mc = this.minecraft;
        if (mc == null || boxW <= 12 || boxH <= 16) {
            return;
        }

        float entityScale = Math.max(0.5F, entity.getGiantessScale());
        float baseHeightPx = Math.min(boxH * 0.88F, boxW * 1.48F);
        float targetHeightPx = baseHeightPx * this.previewZoom;
        float renderScale = targetHeightPx / (BASE_MODEL_HEIGHT_BLOCKS * entityScale);
        float centerX = boxX + boxW * 0.5F;
        float waistY = boxY + boxH * 0.5F + this.previewPanY;
        float footY = waistY + targetHeightPx * 0.50F;

        float oldBodyRot = entity.yBodyRot;
        float oldBodyRotO = entity.yBodyRotO;
        float oldYRot = entity.getYRot();
        float oldYRotO = entity.yRotO;
        float oldXRot = entity.getXRot();
        float oldXRotO = entity.xRotO;
        float oldHeadRot = entity.yHeadRot;
        float oldHeadRotO = entity.yHeadRotO;

        graphics.flush();
        graphics.enableScissor(boxX, boxY, boxX + boxW, boxY + boxH);
        Lighting.setupForEntityInInventory();

        EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
        dispatcher.setRenderShadow(false);

        var poseStack = graphics.pose();
        poseStack.pushPose();
        poseStack.translate(centerX, footY, 160.0D);
        poseStack.mulPoseMatrix(new Matrix4f().scaling(renderScale, renderScale, -renderScale));
        poseStack.mulPose(Axis.ZP.rotationDegrees(180.0F));
        // 围绕腰部中心执行俯仰与水平旋转，缩放与倾斜时主体始终稳居视口中央
        poseStack.translate(0.0F, entityScale, 0.0F);
        poseStack.mulPose(Axis.XP.rotationDegrees(this.previewPitch));
        poseStack.mulPose(Axis.YP.rotationDegrees(this.previewYaw));
        poseStack.translate(0.0F, -entityScale, 0.0F);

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

    private void renderRightCards(GuiGraphics graphics) {
        int cardBg = this.transparentBg ? 0x99161E2F : 0xB8161E2F;
        int border = 0xFF2E3C59;

        // 1. 当前骨骼调节卡
        graphics.fill(this.rightX, this.inspectorY, this.rightX + this.rightW, this.inspectorY + this.inspectorH, cardBg);
        graphics.renderOutline(this.rightX, this.inspectorY, this.rightW, this.inspectorH, border);
        graphics.fill(this.rightX, this.inspectorY + 1, this.rightX + 2, this.inspectorY + this.inspectorH - 1, 0xFF55C2FF);

        boolean compact = this.inspectorH < 102;
        int padX = 5;
        int textX = this.rightX + padX + 1;
        int titleY = this.inspectorY + (compact ? 4 : 6);
        String boneLabel = I18n.get(this.selectedBone.getTranslationKey());

        if (this.selectedBone == GiantessBoneSlot.PELVIS) {
            int subBtnW = (this.rightW - padX * 2) >= 152 ? 32 : 26;
            int maxTitleW = Math.max(24, this.rightW - padX * 2 - subBtnW * 2 - 8);
            String title = this.rightW >= 186 ? ("骨骼: " + boneLabel) : boneLabel;
            graphics.drawString(this.font, this.font.plainSubstrByWidth(title, maxTitleW),
                    textX, titleY, 0xFFFFFFFF, false);
        } else {
            String dofTag = isSingleAxisBone(this.selectedBone) ? "单轴弯曲" : "三轴旋转";
            int tagW = this.font.width(dofTag) + 6;
            int tagX = this.rightX + this.rightW - tagW - 5;
            graphics.fill(tagX, titleY - 1, tagX + tagW, titleY + 9, 0xFF22304A);
            graphics.renderOutline(tagX, titleY - 1, tagW, 10, 0xFF3E5278);
            graphics.drawString(this.font, dofTag, tagX + 3, titleY, 0xFF8CD6FF, false);

            int maxTitleW = Math.max(24, tagX - textX - 4);
            String title = this.rightW >= 180 ? ("骨骼: " + boneLabel) : boneLabel;
            graphics.drawString(this.font, this.font.plainSubstrByWidth(title, maxTitleW),
                    textX, titleY, 0xFFFFFFFF, false);
        }

        // 当调节卡滑块下方有充裕高度时，展示清晰的参数摘要与快捷键提示（严格跟随滑块底边，绝不重叠）
        int infoBoxY = this.inspectorSlidersBottomY + 5;
        int infoBoxH = this.inspectorY + this.inspectorH - infoBoxY - 4;
        if (infoBoxH >= 18) {
            int boxX = this.rightX + 5;
            int boxW = this.rightW - 10;
            graphics.fill(boxX, infoBoxY, boxX + boxW, infoBoxY + infoBoxH, 0x70101624);
            graphics.renderOutline(boxX, infoBoxY, boxW, infoBoxH, 0x55304060);

            PoseBoneFrame frame = this.getOrCreateCurrentFrame(this.selectedBone);
            String line1;
            if (this.selectedBone == GiantessBoneSlot.PELVIS) {
                line1 = this.pelvisOffsetMode
                        ? String.format(Locale.ROOT, "旋转: X%.0f° Y%.0f° Z%.0f°",
                                frame.rotX(), frame.rotY(), frame.rotZ())
                        : String.format(Locale.ROOT, "位移: X%.1f Y%.1f Z%.1f px",
                                frame.offsetX(), frame.offsetY(), frame.offsetZ());
            } else if (isSingleAxisBone(this.selectedBone)) {
                line1 = "肘/膝仅开放安全单轴俯仰，防反折";
            } else {
                line1 = String.format(Locale.ROOT, "当前: X%.1f° Y%.1f° Z%.1f°",
                        frame.rotX(), frame.rotY(), frame.rotZ());
            }
            graphics.drawString(this.font, this.font.plainSubstrByWidth(line1, boxW - 8),
                    boxX + 4, infoBoxY + 4, 0xFFB8C7E0, false);

            if (infoBoxH >= 28) {
                String line2 = "右键滑块归零 · [ / ] 切换关键帧";
                graphics.drawString(this.font, this.font.plainSubstrByWidth(line2, boxW - 8),
                        boxX + 4, infoBoxY + 15, 0xFF7B8BA6, false);
            }
        }

        // 2. 下方姿态工具卡
        graphics.fill(this.rightX, this.toolCardY, this.rightX + this.rightW, this.toolCardY + this.toolCardH, cardBg);
        graphics.renderOutline(this.rightX, this.toolCardY, this.rightW, this.toolCardH, border);
        if (!this.compactTools) {
            Component toolsTitle = UiIcons.label(UiIcons.MANAGE, ChatFormatting.GOLD, "姿态工具", ChatFormatting.WHITE);
            graphics.drawString(this.font, toolsTitle, this.rightX + 5, this.toolCardY + 4, 0xFFFFFFFF, false);
        }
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

    // ==================== 骨骼解剖自由度与工具方法 ====================

    private static boolean isBoneModified(@Nullable PoseBoneFrame frame) {
        if (frame == null) {
            return false;
        }
        return (frame.hasRot() && (Math.abs(frame.rotX()) > 0.05F
                || Math.abs(frame.rotY()) > 0.05F
                || Math.abs(frame.rotZ()) > 0.05F))
                || (frame.hasOffset() && (Math.abs(frame.offsetX()) > 0.05F
                || Math.abs(frame.offsetY()) > 0.05F
                || Math.abs(frame.offsetZ()) > 0.05F));
    }

    private static boolean isSingleAxisBone(GiantessBoneSlot slot) {
        return slot == GiantessBoneSlot.LEFT_ARM_LOWER
                || slot == GiantessBoneSlot.RIGHT_ARM_LOWER
                || slot == GiantessBoneSlot.LEFT_LEG_LOWER
                || slot == GiantessBoneSlot.RIGHT_LEG_LOWER;
    }

    private static float resolveRotXMin(GiantessBoneSlot slot) {
        return switch (slot) {
            case LEFT_ARM_LOWER, RIGHT_ARM_LOWER -> 0.0F;
            case LEFT_LEG_LOWER, RIGHT_LEG_LOWER -> -152.0F;
            case LEFT_FOOT, RIGHT_FOOT -> -75.0F;
            case HEAD -> -65.0F;
            default -> -180.0F;
        };
    }

    private static float resolveRotXMax(GiantessBoneSlot slot) {
        return switch (slot) {
            case LEFT_ARM_LOWER, RIGHT_ARM_LOWER -> 145.0F;
            case LEFT_LEG_LOWER, RIGHT_LEG_LOWER -> 0.0F;
            case LEFT_FOOT, RIGHT_FOOT -> 75.0F;
            case HEAD -> 65.0F;
            default -> 180.0F;
        };
    }

    private static float resolveRotYMin(GiantessBoneSlot slot) {
        return slot == GiantessBoneSlot.HEAD ? -75.0F : -180.0F;
    }

    private static float resolveRotYMax(GiantessBoneSlot slot) {
        return slot == GiantessBoneSlot.HEAD ? 75.0F : 180.0F;
    }

    private static float resolveRotZMin(GiantessBoneSlot slot) {
        return slot == GiantessBoneSlot.HEAD ? -60.0F : -180.0F;
    }

    private static float resolveRotZMax(GiantessBoneSlot slot) {
        return slot == GiantessBoneSlot.HEAD ? 60.0F : 180.0F;
    }

    @Nullable
    private static GiantessBoneSlot getOppositeLimbSlot(GiantessBoneSlot slot) {
        return switch (slot) {
            case LEFT_ARM_UPPER -> GiantessBoneSlot.RIGHT_ARM_UPPER;
            case RIGHT_ARM_UPPER -> GiantessBoneSlot.LEFT_ARM_UPPER;
            case LEFT_ARM_LOWER -> GiantessBoneSlot.RIGHT_ARM_LOWER;
            case RIGHT_ARM_LOWER -> GiantessBoneSlot.LEFT_ARM_LOWER;
            case LEFT_HAND -> GiantessBoneSlot.RIGHT_HAND;
            case RIGHT_HAND -> GiantessBoneSlot.LEFT_HAND;
            case LEFT_LEG_UPPER -> GiantessBoneSlot.RIGHT_LEG_UPPER;
            case RIGHT_LEG_UPPER -> GiantessBoneSlot.LEFT_LEG_UPPER;
            case LEFT_LEG_LOWER -> GiantessBoneSlot.RIGHT_LEG_LOWER;
            case RIGHT_LEG_LOWER -> GiantessBoneSlot.LEFT_LEG_LOWER;
            case LEFT_FOOT -> GiantessBoneSlot.RIGHT_FOOT;
            case RIGHT_FOOT -> GiantessBoneSlot.LEFT_FOOT;
            default -> null;
        };
    }

    private static String getEasingDisplayName(String easing) {
        return switch (PoseKeyframe.normalizeEasing(easing)) {
            case "linear" -> "线性";
            case "ease_in" -> "缓入";
            case "ease_out" -> "缓出";
            case "step" -> "阶梯";
            default -> "平滑";
        };
    }

    private static String formatCompactNum(float val) {
        if (Math.abs(val - Math.round(val)) < 0.05F) {
            return String.valueOf(Math.round(val));
        }
        return String.format(Locale.ROOT, "%.1f", val);
    }

    @Override
    public void onClose() {
        this.flushPendingNetworkUpdates(true);
        Minecraft.getInstance().setScreen(this.parentScreen);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ==================== 内部数据与深色终端滑块控件 ====================

    private record BoneListEntry(boolean isHeader, @Nullable String headerTitle, @Nullable GiantessBoneSlot slot) {
        static BoneListEntry header(String title) {
            return new BoneListEntry(true, title, null);
        }

        static BoneListEntry bone(GiantessBoneSlot slot) {
            return new BoneListEntry(false, null, slot);
        }
    }

    /**
     * 深色科技终端风自绘滑块（支持中心零点双向填充、时间轴关键帧标记与右键归零）。
     */
    private static final class StudioSlider extends AbstractSliderButton {

        private final String label;
        private final String unit;
        private final float min;
        private final float max;
        private final int accentColor;
        private final Consumer<Float> onChanged;

        @Nullable
        private List<PoseKeyframe> markerKeyframes = null;
        private int activeMarkerIndex = -1;

        StudioSlider(int x, int y, int width, int height,
                     String label, String unit,
                     float min, float max, float initial,
                     int accentColor, Consumer<Float> onChanged) {
            super(x, y, width, height, Component.empty(), normalize(initial, min, max));
            this.label = label;
            this.unit = unit;
            this.min = min;
            this.max = max;
            this.accentColor = accentColor;
            this.onChanged = onChanged;
            this.updateMessage();
        }

        private static double normalize(float val, float min, float max) {
            if ((max - min) <= 1.0E-4F) {
                return 0.0D;
            }
            return Mth.clamp((val - min) / (max - min), 0.0D, 1.0D);
        }

        void setTimelineMarkers(List<PoseKeyframe> keyframes, int activeIndex) {
            this.markerKeyframes = keyframes;
            this.activeMarkerIndex = activeIndex;
        }

        void setValueSilently(float realValue) {
            this.value = normalize(realValue, this.min, this.max);
            this.updateMessage();
        }

        void resetToZero() {
            float target = Mth.clamp(0.0F, this.min, this.max);
            this.value = normalize(target, this.min, this.max);
            this.updateMessage();
            this.applyValue();
        }

        private float getCurrentValue() {
            return (float) Mth.lerp(this.value, this.min, this.max);
        }

        @Override
        protected void updateMessage() {
            this.setMessage(Component.literal(this.label));
        }

        @Override
        protected void applyValue() {
            this.onChanged.accept(this.getCurrentValue());
        }

        @Override
        public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            int x = this.getX();
            int y = this.getY();
            int w = this.getWidth();
            int h = this.getHeight();
            boolean hovered = this.isActive() && this.isHoveredOrFocused();

            // 1. 深色轨道底板与边框
            graphics.fill(x, y, x + w, y + h, hovered ? 0xFF1F283D : 0xFF161E2F);
            graphics.renderOutline(x, y, w, h, hovered ? 0xFF5CC8FF : 0xFF344463);

            int innerX = x + 2;
            int innerW = Math.max(4, w - 4);
            int thumbX = innerX + Math.round((float) this.value * (innerW - 3));
            int fillColor = (this.accentColor & 0x00FFFFFF) | 0x44000000;

            // 2. 数值条（双向对称轴从 0 刻线向两侧展开；单向轴从左向右填充）
            if (this.min < 0.0F && this.max > 0.0F) {
                float zeroRatio = (0.0F - this.min) / (this.max - this.min);
                int zeroX = innerX + Math.round(zeroRatio * innerW);
                int fillLeft = Math.min(zeroX, thumbX + 1);
                int fillRight = Math.max(zeroX, thumbX + 1);
                if (fillRight > fillLeft) {
                    graphics.fill(fillLeft, y + 2, fillRight, y + h - 2, fillColor);
                }
                graphics.fill(zeroX, y + 2, zeroX + 1, y + h - 2, 0x668CA0C4);
            } else {
                int fillRight = Math.max(innerX, thumbX + 1);
                if (fillRight > innerX) {
                    graphics.fill(innerX, y + 2, fillRight, y + h - 2, fillColor);
                }
            }

            // 3. 若为时间轴滑块，绘制全部关键帧标记竖线
            if (this.markerKeyframes != null && (this.max - this.min) > 1.0E-4F) {
                for (int i = 0; i < this.markerKeyframes.size(); i++) {
                    PoseKeyframe kf = this.markerKeyframes.get(i);
                    float ratio = (float) normalize(kf.tick(), this.min, this.max);
                    int mx = innerX + Math.round(ratio * (innerW - 2));
                    boolean active = (i == this.activeMarkerIndex);
                    int markerColor = active ? 0xFF45E6A8 : 0xCC55C2FF;
                    graphics.fill(mx, y + 2, mx + (active ? 2 : 1), y + h - 2, markerColor);
                }
            }

            // 4. 游标指示条
            graphics.fill(thumbX, y + 1, thumbX + 3, y + h - 1, hovered ? 0xFFFFFFFF : this.accentColor);

            // 5. 左右对齐标签与数值（严格裁剪防溢出）
            Font font = Minecraft.getInstance().font;
            String valStr = this.markerKeyframes != null
                    ? (Math.round(this.getCurrentValue()) + this.unit)
                    : (String.format(Locale.ROOT, "%.1f", this.getCurrentValue()) + this.unit);
            int valW = font.width(valStr);
            int textY = y + (h - 8) / 2;

            graphics.enableScissor(x + 2, y + 1, x + w - 2, y + h - 1);
            try {
                int maxLabelW = Math.max(12, w - valW - 14);
                String clippedLabel = font.width(this.label) <= maxLabelW
                        ? this.label
                        : font.plainSubstrByWidth(this.label, maxLabelW);
                graphics.drawString(font, clippedLabel, x + 5, textY, 0xFFE6EEF8, false);
                graphics.drawString(font, valStr, x + w - valW - 5, textY, 0xFFFFFFFF, false);
            } finally {
                graphics.disableScissor();
            }
        }
    }
}
