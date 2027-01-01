package work.wstudio.gtsandbox.client.gui;

import com.google.gson.JsonArray;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.loading.FMLPaths;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.api.pose.ActionClip;
import work.wstudio.gtsandbox.api.pose.ActionClipCatalog;
import work.wstudio.gtsandbox.api.pose.ActionPackCodec;
import work.wstudio.gtsandbox.api.pose.PoseBoneFrame;
import work.wstudio.gtsandbox.api.pose.PoseKeyframe;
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
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * 纯客户端 Pose Studio MVP 编辑器界面（仅 {@code Dist.CLIENT}）。
 * <p>
 * 支持：
 * <ul>
 *   <li>分组骨骼点选（核心躯干 / 手臂与手腕 / 腿部与脚掌）；</li>
 *   <li>按骨骼解剖特性自适应显示旋转/位移滑块（肘膝仅保留安全范围单轴 {@code rotX}，脚掌仅保留 {@code rotY/rotZ}，
 *       选中 {@code PELVIS} 额外显示 {@code offsetX/Y/Z}）；</li>
 *   <li>一键左右肢体镜像（自动翻转 {@code Y/Z} 符号）与「内置预设」循环快捷体验；</li>
 *   <li>单行关键帧时间轴（增删帧、切换 {@code easing}、拖拽时间游标、播放/停止/循环）；</li>
 *   <li>本地 JSON 导入导出（{@code config/gtsandbox/poses/}，对齐 {@code version = 1} 规范）。</li>
 * </ul>
 */
@OnlyIn(Dist.CLIENT)
public class GiantessPoseStudioScreen extends Screen {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String[] EASINGS = {"smoothstep", "linear", "ease_in", "ease_out", "step"};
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

    private static final int BG_DARK = 0xE614161A;
    private static final int PANEL_BG = 0xD81E2229;
    private static final int BORDER_COLOR = 0xFF3E4654;
    private static final int ACCENT_COLOR = 0xFF5FA8FF;

    private final UUID giantessUuid;
    @Nullable
    private final Screen parentScreen;

    private final List<PoseKeyframe> keyframes = new ArrayList<>();
    private int currentKeyframeIndex = 0;
    private int builtinPresetIndex = -1;
    private GiantessBoneSlot selectedBone = GiantessBoneSlot.TORSO;
    private int durationTicks = 40;
    private boolean loop = true;
    private boolean frozen = true;
    private boolean snapMode = true;
    private ActionClip.BlendMode blendMode = ActionClip.BlendMode.OVERRIDE;
    private String poseId = "local:studio_pose";
    private String poseDisplayName = "Pose Studio 作品";
    private String statusMessage = "";

    private FloatSlider rotXSlider;
    private FloatSlider rotYSlider;
    private FloatSlider rotZSlider;
    private FloatSlider offXSlider;
    private FloatSlider offYSlider;
    private FloatSlider offZSlider;
    private FloatSlider timelineSlider;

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
        this.clearWidgets();
        this.ensureKeyframesNonEmpty();

        int panelW = Math.min(540, this.width - 24);
        int panelH = Math.min(310, this.height - 24);
        int left = (this.width - panelW) / 2;
        int top = (this.height - panelH) / 2;

        // 1. 左侧骨骼选择列表（分 2 列紧凑排列）
        int boneX = left + 10;
        int boneY = top + 30;
        int btnW = 92;
        int btnH = 18;
        for (int i = 0; i < EDITABLE_BONES.size(); i++) {
            GiantessBoneSlot slot = EDITABLE_BONES.get(i);
            int col = i / 8;
            int row = i % 8;
            int bx = boneX + col * (btnW + 4);
            int by = boneY + row * (btnH + 3);
            boolean active = (slot == this.selectedBone);
            Component boneLabel = Component.literal(active ? "> " : "")
                    .append(Component.translatable(slot.getTranslationKey()));
            Button btn = Button.builder(
                    boneLabel,
                    b -> {
                        this.selectedBone = slot;
                        this.init();
                    }
            ).bounds(bx, by, btnW, btnH).build();
            this.addRenderableWidget(btn);
        }

        // 第 16 格（第 2 列底格）放置紧凑「内置预设」循环切换按钮，零额外高度开销
        int presetX = boneX + (btnW + 4);
        int presetY = boneY + 7 * (btnH + 3);
        Button presetBtn = Button.builder(
                Component.translatable("gtsandbox.gui.pose_studio.builtin_preset"),
                b -> this.cycleBuiltinPreset()
        ).bounds(presetX, presetY, btnW, btnH)
                .tooltip(Tooltip.create(Component.translatable("gtsandbox.gui.pose_studio.builtin_preset.tip")))
                .build();
        this.addRenderableWidget(presetBtn);

        // 2. 右侧滑块区（按骨骼解剖自由度自动限幅与显隐）
        int ctrlX = boneX + (btnW + 4) * 2 + 12;
        int ctrlW = Math.max(180, left + panelW - ctrlX - 12);
        PoseBoneFrame curFrame = this.getOrCreateCurrentFrame(this.selectedBone);
        boolean singleAxis = isSingleAxisBone(this.selectedBone);
        boolean footBone = isFootBone(this.selectedBone);
        float rotXMin = resolveRotXMin(this.selectedBone);
        float rotXMax = resolveRotXMax(this.selectedBone);

        int sy = top + 32;
        this.rotXSlider = new FloatSlider(ctrlX, sy, ctrlW, 18, "Rot X", rotXMin, rotXMax, curFrame.rotX(), v -> {
            this.updateCurrentBoneRot(v, null, null);
        });
        this.rotXSlider.visible = !footBone;
        this.addRenderableWidget(this.rotXSlider);
        sy += 22;

        this.rotYSlider = new FloatSlider(ctrlX, sy, ctrlW, 18, "Rot Y", -180.0F, 180.0F, curFrame.rotY(), v -> {
            this.updateCurrentBoneRot(null, v, null);
        });
        this.rotYSlider.visible = !singleAxis;
        this.addRenderableWidget(this.rotYSlider);
        sy += 22;

        this.rotZSlider = new FloatSlider(ctrlX, sy, ctrlW, 18, "Rot Z", -180.0F, 180.0F, curFrame.rotZ(), v -> {
            this.updateCurrentBoneRot(null, null, v);
        });
        this.rotZSlider.visible = !singleAxis;
        this.addRenderableWidget(this.rotZSlider);
        sy += 24;

        boolean showOffset = (this.selectedBone == GiantessBoneSlot.PELVIS);
        this.offXSlider = new FloatSlider(ctrlX, sy, ctrlW, 18, "Offset X", -16.0F, 16.0F, curFrame.offsetX(), v -> {
            this.updateCurrentBoneOffset(v, null, null);
        });
        this.offXSlider.visible = showOffset;
        this.addRenderableWidget(this.offXSlider);
        sy += 22;

        this.offYSlider = new FloatSlider(ctrlX, sy, ctrlW, 18, "Offset Y", -16.0F, 16.0F, curFrame.offsetY(), v -> {
            this.updateCurrentBoneOffset(null, v, null);
        });
        this.offYSlider.visible = showOffset;
        this.addRenderableWidget(this.offYSlider);
        sy += 22;

        this.offZSlider = new FloatSlider(ctrlX, sy, ctrlW, 18, "Offset Z", -16.0F, 16.0F, curFrame.offsetZ(), v -> {
            this.updateCurrentBoneOffset(null, null, v);
        });
        this.offZSlider.visible = showOffset;
        this.addRenderableWidget(this.offZSlider);

        // 3. 操作按钮行（镜像 / 模式 / 冻结 / 定格 / 重置）
        int opY = top + panelH - 96;
        int opW = (panelW - 20 - 16) / 5;
        this.addRenderableWidget(Button.builder(
                Component.translatable("gtsandbox.gui.pose_studio.mirror"),
                b -> this.mirrorSelectedBone()
        ).bounds(left + 10, opY, opW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal(this.blendMode == ActionClip.BlendMode.ADDITIVE ? "叠加" : "覆盖"),
                b -> {
                    this.blendMode = this.blendMode == ActionClip.BlendMode.ADDITIVE
                            ? ActionClip.BlendMode.OVERRIDE
                            : ActionClip.BlendMode.ADDITIVE;
                    this.sendPreviewPacket(false);
                    this.init();
                }
        ).bounds(left + 10 + (opW + 4), opY, opW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal(this.frozen ? "冻结: 开" : "冻结: 关"),
                b -> {
                    this.frozen = !this.frozen;
                    ModNetwork.CHANNEL.sendToServer(new PoseStudioPackets.C2SPoseStudioActionPacket(
                            this.giantessUuid, PoseStudioPackets.OP_SET_FROZEN, this.frozen, false, 0.0F, ""));
                    this.init();
                }
        ).bounds(left + 10 + (opW + 4) * 2, opY, opW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal(this.snapMode ? "定格: 开" : "平滑: 开"),
                b -> {
                    this.snapMode = !this.snapMode;
                    this.init();
                }
        ).bounds(left + 10 + (opW + 4) * 3, opY, opW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.translatable("gtsandbox.gui.pose_studio.reset_bone"),
                b -> this.resetSelectedBone()
        ).bounds(left + 10 + (opW + 4) * 4, opY, opW, 18).build());

        // 4. 单行关键帧时间轴与游标
        int tlY = top + panelH - 72;
        PoseKeyframe curKf = this.keyframes.get(this.currentKeyframeIndex);
        this.timelineSlider = new FloatSlider(left + 10, tlY, panelW - 20, 18,
                "Tick (" + (this.currentKeyframeIndex + 1) + "/" + this.keyframes.size() + ")",
                0.0F, Math.max(1.0F, this.durationTicks), curKf.tick(),
                v -> {
                    ModNetwork.CHANNEL.sendToServer(new PoseStudioPackets.C2SPoseStudioActionPacket(
                            this.giantessUuid, PoseStudioPackets.OP_SEEK, this.snapMode, false, v, ""));
                });
        this.addRenderableWidget(this.timelineSlider);

        int kfY = top + panelH - 50;
        int kfBtnW = (panelW - 20 - 20) / 6;
        this.addRenderableWidget(Button.builder(Component.literal("上一帧"), b -> {
            if (this.currentKeyframeIndex > 0) {
                this.currentKeyframeIndex--;
                this.sendPreviewPacket(false);
                this.init();
            }
        }).bounds(left + 10, kfY, kfBtnW, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("下一帧"), b -> {
            if (this.currentKeyframeIndex + 1 < this.keyframes.size()) {
                this.currentKeyframeIndex++;
                this.sendPreviewPacket(false);
                this.init();
            }
        }).bounds(left + 10 + (kfBtnW + 4), kfY, kfBtnW, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("+ 关键帧"), b -> this.addKeyframe())
                .bounds(left + 10 + (kfBtnW + 4) * 2, kfY, kfBtnW, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("- 删帧"), b -> this.removeCurrentKeyframe())
                .bounds(left + 10 + (kfBtnW + 4) * 3, kfY, kfBtnW, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("曲线: " + curKf.easing()), b -> this.cycleEasing())
                .bounds(left + 10 + (kfBtnW + 4) * 4, kfY, kfBtnW, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal(this.loop ? "循环: 开" : "循环: 关"), b -> {
            this.loop = !this.loop;
            this.init();
        }).bounds(left + 10 + (kfBtnW + 4) * 5, kfY, kfBtnW, 18).build());

        // 5. 底部播放 / 停止 / 导入 / 导出 / 关闭
        int botY = top + panelH - 26;
        int botW = (panelW - 20 - 16) / 5;
        this.addRenderableWidget(Button.builder(Component.literal("播放"), b -> this.sendPreviewPacket(true))
                .bounds(left + 10, botY, botW, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("停止并恢复"), b -> {
            ModNetwork.CHANNEL.sendToServer(new PoseStudioPackets.C2SPoseStudioActionPacket(
                    this.giantessUuid, PoseStudioPackets.OP_STOP, false, true, 0.0F, ""));
            this.frozen = false;
            this.statusMessage = "已停止动作并恢复自然行为";
            this.init();
        }).bounds(left + 10 + (botW + 4), botY, botW, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("导入 JSON"), b -> this.importLatestPoseJson())
                .bounds(left + 10 + (botW + 4) * 2, botY, botW, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("导出 JSON"), b -> this.exportPoseJson())
                .bounds(left + 10 + (botW + 4) * 3, botY, botW, 18).build());
        this.addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> this.onClose())
                .bounds(left + 10 + (botW + 4) * 4, botY, botW, 18).build());
    }

    /** 循环载入 {@link ActionClipCatalog#getBuiltinClips()} 中的内置预设动作并立即播放预览。 */
    private void cycleBuiltinPreset() {
        List<ActionClip> builtins = ActionClipCatalog.getBuiltinClips();
        if (builtins.isEmpty()) {
            this.statusMessage = "暂无可用内置预设";
            return;
        }
        this.builtinPresetIndex = (this.builtinPresetIndex + 1) % builtins.size();
        ActionClip preset = builtins.get(this.builtinPresetIndex);
        this.loadClipIntoEditor(preset);
        this.statusMessage = "预设(" + (this.builtinPresetIndex + 1) + "/" + builtins.size() + "): "
                + preset.displayName();
        this.sendPreviewPacket(true);
        this.init();
    }

    /** 将一个完整 {@link ActionClip} 载入当前编辑器状态（供内置预设与 JSON 导入复用）。 */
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
    }

    private void ensureKeyframesNonEmpty() {
        if (this.keyframes.isEmpty()) {
            this.keyframes.add(new PoseKeyframe(0, "smoothstep", new EnumMap<>(GiantessBoneSlot.class)));
        }
        this.currentKeyframeIndex = Mth.clamp(this.currentKeyframeIndex, 0, this.keyframes.size() - 1);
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
        this.sendPreviewPacket(false);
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
        this.sendPreviewPacket(false);
    }

    private void resetSelectedBone() {
        PoseKeyframe kf = this.keyframes.get(this.currentKeyframeIndex);
        EnumMap<GiantessBoneSlot, PoseBoneFrame> map = new EnumMap<>(GiantessBoneSlot.class);
        map.putAll(kf.bones());
        map.remove(this.selectedBone);
        this.keyframes.set(this.currentKeyframeIndex, new PoseKeyframe(kf.tick(), kf.easing(), map));
        this.sendPreviewPacket(false);
        this.init();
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
        this.sendPreviewPacket(false);
    }

    private void addKeyframe() {
        PoseKeyframe cur = this.keyframes.get(this.currentKeyframeIndex);
        int newTick = cur.tick() + 10;
        if (newTick > this.durationTicks) {
            this.durationTicks = Math.max(this.durationTicks + 20, newTick);
        }
        // 若目标时刻已存在关键帧，顺延至首个空槽位避免重叠帧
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
        this.init();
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
        this.init();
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
        this.sendPreviewPacket(false);
        this.init();
    }

    private ActionClip buildCurrentClip() {
        int maxKfTick = 0;
        for (PoseKeyframe kf : this.keyframes) {
            if (kf.tick() > maxKfTick) {
                maxKfTick = kf.tick();
            }
        }
        int dur = this.keyframes.size() <= 1 ? 0 : Math.max(this.durationTicks, maxKfTick);
        // 导出或二次编辑时若原 ID 为内置前缀，自动切换为 local: 命名空间避免污染内置目录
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

    private void sendPreviewPacket(boolean playFull) {
        ActionClip clip;
        if (playFull) {
            clip = this.buildCurrentClip();
        } else {
            PoseKeyframe curKf = this.keyframes.get(this.currentKeyframeIndex);
            clip = new ActionClip(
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
        }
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
            this.statusMessage = "已导出: " + fileName;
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
            this.sendPreviewPacket(true);
            this.statusMessage = "已导入: " + latest.getFileName();
            this.init();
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

    private static boolean isSingleAxisBone(GiantessBoneSlot slot) {
        return slot == GiantessBoneSlot.LEFT_ARM_LOWER
                || slot == GiantessBoneSlot.RIGHT_ARM_LOWER
                || slot == GiantessBoneSlot.LEFT_LEG_LOWER
                || slot == GiantessBoneSlot.RIGHT_LEG_LOWER;
    }

    private static boolean isFootBone(GiantessBoneSlot slot) {
        return slot == GiantessBoneSlot.LEFT_FOOT || slot == GiantessBoneSlot.RIGHT_FOOT;
    }

    private static float resolveRotXMin(GiantessBoneSlot slot) {
        if (slot == GiantessBoneSlot.LEFT_ARM_LOWER || slot == GiantessBoneSlot.RIGHT_ARM_LOWER) {
            return 0.0F;
        }
        if (slot == GiantessBoneSlot.LEFT_LEG_LOWER || slot == GiantessBoneSlot.RIGHT_LEG_LOWER) {
            return -152.0F;
        }
        return -180.0F;
    }

    private static float resolveRotXMax(GiantessBoneSlot slot) {
        if (slot == GiantessBoneSlot.LEFT_ARM_LOWER || slot == GiantessBoneSlot.RIGHT_ARM_LOWER) {
            return 145.0F;
        }
        if (slot == GiantessBoneSlot.LEFT_LEG_LOWER || slot == GiantessBoneSlot.RIGHT_LEG_LOWER) {
            return 0.0F;
        }
        return 180.0F;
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

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics);
        int panelW = Math.min(540, this.width - 24);
        int panelH = Math.min(310, this.height - 24);
        int left = (this.width - panelW) / 2;
        int top = (this.height - panelH) / 2;

        graphics.fill(left, top, left + panelW, top + panelH, BG_DARK);
        graphics.renderOutline(left, top, panelW, panelH, BORDER_COLOR);
        graphics.fill(left + 1, top + 1, left + panelW - 1, top + 24, PANEL_BG);

        graphics.drawString(this.font, this.title, left + 10, top + 8, ACCENT_COLOR, false);
        if (!this.statusMessage.isEmpty()) {
            int maxStatusW = Math.max(80, panelW - this.font.width(this.title) - 30);
            String displayMsg = this.font.width(this.statusMessage) <= maxStatusW
                    ? this.statusMessage
                    : this.font.plainSubstrByWidth(this.statusMessage, Math.max(20, maxStatusW - 8)) + "...";
            int msgW = this.font.width(displayMsg);
            graphics.drawString(this.font, displayMsg, left + panelW - msgW - 10, top + 8, 0xFFCFD8E3, false);
        }

        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(this.parentScreen);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private static final class FloatSlider extends AbstractSliderButton {
        private final String label;
        private final float min;
        private final float max;
        private final Consumer<Float> onChanged;

        FloatSlider(int x, int y, int width, int height, String label,
                    float min, float max, float initial, Consumer<Float> onChanged) {
            super(x, y, width, height, Component.empty(),
                    (max - min) <= 1.0E-4F ? 0.0D : Mth.clamp((initial - min) / (max - min), 0.0D, 1.0D));
            this.label = label;
            this.min = min;
            this.max = max;
            this.onChanged = onChanged;
            this.updateMessage();
        }

        private float getCurrentValue() {
            return (float) Mth.lerp(this.value, this.min, this.max);
        }

        @Override
        protected void updateMessage() {
            this.setMessage(Component.literal(String.format("%s: %.1f", this.label, this.getCurrentValue())));
        }

        @Override
        protected void applyValue() {
            this.onChanged.accept(this.getCurrentValue());
        }
    }
}
