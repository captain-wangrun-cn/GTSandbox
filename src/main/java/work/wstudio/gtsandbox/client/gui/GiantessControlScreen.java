package work.wstudio.gtsandbox.client.gui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.item.GiantessControllerItem;
import work.wstudio.gtsandbox.network.GiantessSummary;
import work.wstudio.gtsandbox.network.ModNetwork;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 巨大娘实体管理与快捷行为控制面板（Shift + 右键控制终端打开）：
 * - 左侧：展示当前维度所有已放置的巨大娘实体，点击即可指定操作对象（支持翻页与实时刷新）；
 * - 右侧：针对所选巨人一键调整体型、脚步声传播倍率、触发各类行为、传送、删除，以及配置右键快捷动作。
 */
public class GiantessControlScreen extends Screen {

    private static final int PANEL_W = 404;
    private static final int PANEL_H = 336;
    private static final int LEFT_W = 142;
    private static final int ITEMS_PER_PAGE = 10;

    private List<GiantessSummary> summaries = new ArrayList<>();
    @Nullable
    private UUID selectedUuid;
    private int quickMode;
    private int page = 0;
    private boolean confirmDelete = false;

    public GiantessControlScreen(List<GiantessSummary> summaries, @Nullable UUID selectedUuid, int quickMode) {
        super(Component.literal("巨大娘控制终端"));
        this.summaries = new ArrayList<>(summaries);
        this.selectedUuid = selectedUuid;
        this.quickMode = quickMode;
    }

    public void updateSnapshot(List<GiantessSummary> summaries, @Nullable UUID selectedUuid, int quickMode) {
        this.summaries = new ArrayList<>(summaries);
        this.selectedUuid = selectedUuid;
        this.quickMode = quickMode;
        this.confirmDelete = false;

        int maxPage = Math.max(0, (this.summaries.size() - 1) / ITEMS_PER_PAGE);
        this.page = Mth.clamp(this.page, 0, maxPage);
        this.rebuildWidgets();
    }

    @Override
    protected void init() {
        super.init();

        int left = (this.width - PANEL_W) / 2;
        int top = (this.height - PANEL_H) / 2;

        // ==================== 左侧：已放置的巨人实体列表 ====================
        int listX = left + 8;
        int listY = top + 28;
        int listItemW = LEFT_W - 14;
        int startIdx = this.page * ITEMS_PER_PAGE;
        int endIdx = Math.min(this.summaries.size(), startIdx + ITEMS_PER_PAGE);

        for (int i = startIdx; i < endIdx; i++) {
            GiantessSummary s = this.summaries.get(i);
            boolean isSelected = s.uuid().equals(this.selectedUuid);
            String prefix = isSelected ? "§a▶ " : "§7";
            String text = String.format("%s%s §f[%.0fx] §7%.0fm", prefix, s.label(), s.scale(), s.distance());
            int rowY = listY + (i - startIdx) * 24;

            this.addRenderableWidget(Button.builder(Component.literal(text), btn -> {
                this.selectedUuid = s.uuid();
                this.confirmDelete = false;
                ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                        s.uuid(), ModNetwork.ACTION_SELECT_BIND, 0.0F, false));
                this.rebuildWidgets();
            }).bounds(listX, rowY, listItemW, 20).build());
        }

        // 左侧底部：翻页与刷新
        int totalPages = Math.max(1, (this.summaries.size() + ITEMS_PER_PAGE - 1) / ITEMS_PER_PAGE);
        int bottomY = top + PANEL_H - 28;
        this.addRenderableWidget(Button.builder(Component.literal("<"), btn -> {
            if (this.page > 0) {
                this.page--;
                this.rebuildWidgets();
            }
        }).bounds(listX, bottomY, 24, 20).build()).active = this.page > 0;

        this.addRenderableWidget(Button.builder(Component.literal("刷新"), btn ->
                ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SRequestGiantessListPacket(false))
        ).bounds(listX + 28, bottomY, listItemW - 56, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal(">"), btn -> {
            if (this.page + 1 < totalPages) {
                this.page++;
                this.rebuildWidgets();
            }
        }).bounds(listX + listItemW - 24, bottomY, 24, 20).build()).active = (this.page + 1) < totalPages;

        // ==================== 右侧：所选巨人控制与实体管理 ====================
        int rightX = left + LEFT_W + 10;
        int rightW = PANEL_W - LEFT_W - 18;

        GiantessSummary sel = this.getSelectedSummary();
        boolean hasSel = sel != null;

        // 1. 体型快速调整（预设 + 微调）
        int yScale = top + 49;
        float[] scalePresets = {5.0F, 10.0F, 20.0F, 35.0F, 50.0F, 60.0F};
        int presetW = 30;
        for (int i = 0; i < scalePresets.length; i++) {
            float sc = scalePresets[i];
            Button b = Button.builder(Component.literal(Math.round(sc) + "x"), btn ->
                    sendAction(sel, ModNetwork.ACTION_SET_SCALE, sc, true, false)
            ).bounds(rightX + i * (presetW + 2), yScale, presetW, 18).build();
            b.active = hasSel;
            this.addRenderableWidget(b);
        }
        Button minusBtn = Button.builder(Component.literal("-2"), btn -> {
            if (sel != null) {
                float next = Mth.clamp(sel.scale() - 2.0F, GiantessDummyEntity.MIN_SCALE, GiantessDummyEntity.MAX_SCALE);
                sendAction(sel, ModNetwork.ACTION_SET_SCALE, next, true, false);
            }
        }).bounds(rightX + 6 * (presetW + 2) + 2, yScale, 20, 18).build();
        minusBtn.active = hasSel;
        this.addRenderableWidget(minusBtn);

        Button plusBtn = Button.builder(Component.literal("+2"), btn -> {
            if (sel != null) {
                float next = Mth.clamp(sel.scale() + 2.0F, GiantessDummyEntity.MIN_SCALE, GiantessDummyEntity.MAX_SCALE);
                sendAction(sel, ModNetwork.ACTION_SET_SCALE, next, true, false);
            }
        }).bounds(rightX + 6 * (presetW + 2) + 24, yScale, 20, 18).build();
        plusBtn.active = hasSel;
        this.addRenderableWidget(plusBtn);

        // 2. 模型外观切换（默认体素白模 / 日式动漫 YSM 风）
        int yModel = top + 82;
        int modelBtnW = (rightW - 4) / GiantessDummyEntity.MODEL_PRESETS.length;
        String currentModel = sel != null ? GiantessDummyEntity.normalizeModelPreset(sel.modelPreset()) : GiantessDummyEntity.DEFAULT_MODEL_PRESET;
        for (int i = 0; i < GiantessDummyEntity.MODEL_PRESETS.length; i++) {
            String preset = GiantessDummyEntity.MODEL_PRESETS[i];
            int idx = i;
            boolean activePreset = hasSel && preset.equals(currentModel);
            String label = (activePreset ? "§a▶ " : "§f") + GiantessDummyEntity.getModelPresetDisplayName(preset);
            Button b = Button.builder(Component.literal(label), btn ->
                    sendAction(sel, ModNetwork.ACTION_SET_MODEL, idx, true, false)
            ).bounds(rightX + i * (modelBtnW + 4), yModel, modelBtnW, 18).build();
            b.active = hasSel;
            this.addRenderableWidget(b);
        }

        // 3. 步伐模式切换（默认自动B类直立跑 / 步行 / 强制B类日常跑 / 指令专属A类压迫大步跑）
        int yPace = top + 115;
        int paceBtnW = (rightW - 9) / GiantessDummyEntity.PACE_COUNT;
        int currentPace = sel != null ? sel.paceMode() : GiantessDummyEntity.PACE_AUTO;
        for (int i = 0; i < GiantessDummyEntity.PACE_COUNT; i++) {
            int paceIdx = i;
            boolean activePace = hasSel && paceIdx == currentPace;
            String pLabel = (activePace ? "§a▶" : "§f") + GiantessDummyEntity.getPaceModeDisplayName(paceIdx);
            Button b = Button.builder(Component.literal(pLabel), btn ->
                    sendAction(sel, ModNetwork.ACTION_SET_PACE, paceIdx, true, false)
            ).bounds(rightX + i * (paceBtnW + 3), yPace, paceBtnW, 18).build();
            b.active = hasSel;
            this.addRenderableWidget(b);
        }

        // 3.5 生活姿态切换（重心物理驱动：站立 / 坐下[崖边荡脚] / 单膝俯身 / 趴下 / 蜷缩猫睡）
        int yPosture = top + 148;
        int posBtnW = (rightW - 12) / GiantessDummyEntity.POSTURE_COUNT;
        int currentPosture = sel != null ? sel.posture() : GiantessDummyEntity.POSTURE_STANDING;
        String[] shortPosNames = {"站立", "坐下", "单膝", "趴下", "猫睡"};
        for (int i = 0; i < GiantessDummyEntity.POSTURE_COUNT; i++) {
            int posIdx = i;
            boolean activePos = hasSel && posIdx == currentPosture;
            String posLabel = (activePos ? "§a▶" : "§f") + shortPosNames[i];
            Button b = Button.builder(Component.literal(posLabel), btn ->
                    sendAction(sel, ModNetwork.ACTION_SET_POSTURE, posIdx, true, false)
            ).bounds(rightX + i * (posBtnW + 3), yPosture, posBtnW, 18).build();
            b.active = hasSel;
            this.addRenderableWidget(b);
        }

        // 4. 脚步声传播倍率调节
        int ySound = top + 181;
        float[] soundPresets = {0.0F, 0.5F, 1.0F, 2.0F, 3.5F};
        String[] soundLabels = {"静音", "0.5x", "默认", "2.0x", "3.5x"};
        int sndW = (rightW - 12) / 5;
        for (int i = 0; i < soundPresets.length; i++) {
            float mult = soundPresets[i];
            Button b = Button.builder(Component.literal(soundLabels[i]), btn ->
                    sendAction(sel, ModNetwork.ACTION_SET_SOUND, mult, true, false)
            ).bounds(rightX + i * (sndW + 3), ySound, sndW, 18).build();
            b.active = hasSel;
            this.addRenderableWidget(b);
        }

        // 5. 行为快捷执行（行1：4列移动；行2：5列互动含「放肩上」）
        int yAct1 = top + 214;
        int w4 = (rightW - 9) / 4;
        addActionButton(rightX, yAct1, w4, 19, "走到准星", sel, ModNetwork.ACTION_GOTO_LOOK, true);
        addActionButton(rightX + w4 + 3, yAct1, w4, 19, "§6奔袭(A)", sel, ModNetwork.ACTION_RUSH_LOOK, true);
        addActionButton(rightX + (w4 + 3) * 2, yAct1, w4, 19,
                sel != null && sel.following() ? "§a关跟随" : "开跟随", sel, ModNetwork.ACTION_TOGGLE_FOLLOW, false);
        addActionButton(rightX + (w4 + 3) * 3, yAct1, w4, 19, "停止", sel, ModNetwork.ACTION_STOP, false);

        int yAct2 = top + 236;
        int w5 = (rightW - 12) / 5;
        addActionButton(rightX, yAct2, w5, 19, "抓取", sel, ModNetwork.ACTION_GRAB, true);
        addActionButton(rightX + w5 + 3, yAct2, w5, 19, "§d放肩", sel, ModNetwork.ACTION_PLACE_SHOULDER, true);
        addActionButton(rightX + (w5 + 3) * 2, yAct2, w5, 19, "放下", sel, ModNetwork.ACTION_RELEASE, true);
        addActionButton(rightX + (w5 + 3) * 3, yAct2, w5, 19, "抛出", sel, ModNetwork.ACTION_THROW, true);
        addActionButton(rightX + (w5 + 3) * 4, yAct2, w5, 19, "攀爬", sel, ModNetwork.ACTION_CLIMB, true);

        // 6. 实体管理（传送与删除）
        int yMgmt = top + 271;
        int w3 = (rightW - 6) / 3;
        addActionButton(rightX, yMgmt, w3, 19, "传到我前方", sel, ModNetwork.ACTION_TP_TO_PLAYER, true);
        addActionButton(rightX + w3 + 3, yMgmt, w3, 19, "传到她身边", sel, ModNetwork.ACTION_TP_PLAYER_TO_HER, true);

        String delLabel = this.confirmDelete ? "§4再点确认删除!" : "§c删除实体";
        Button delBtn = Button.builder(Component.literal(delLabel), btn -> {
            if (sel == null) {
                return;
            }
            if (!this.confirmDelete) {
                this.confirmDelete = true;
                this.rebuildWidgets();
            } else {
                this.confirmDelete = false;
                sendAction(sel, ModNetwork.ACTION_DELETE, 0.0F, true, false);
            }
        }).bounds(rightX + (w3 + 3) * 2, yMgmt, w3, 19).build();
        delBtn.active = hasSel;
        this.addRenderableWidget(delBtn);

        // 6. 绑定手持道具普通右键快捷模式
        int yQuick = top + PANEL_H - 28;
        String modeLabel = "§e右键快捷模式：§f" + GiantessControllerItem.getQuickModeName(this.quickMode) + " §7(点此切换)";
        this.addRenderableWidget(Button.builder(Component.literal(modeLabel), btn -> {
            int nextMode = (this.quickMode + 1) % GiantessControllerItem.MODE_COUNT;
            this.quickMode = nextMode;
            ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                    this.selectedUuid, ModNetwork.ACTION_SET_QUICK_MODE, nextMode, false));
            this.rebuildWidgets();
        }).bounds(rightX, yQuick, rightW, 20).build());
    }

    private void addActionButton(int x, int y, int w, int h, String label,
                                 @Nullable GiantessSummary sel, int actionId, boolean closeAfter) {
        Button b = Button.builder(Component.literal(label), btn ->
                sendAction(sel, actionId, 0.0F, !closeAfter, closeAfter)
        ).bounds(x, y, w, h).build();
        b.active = sel != null;
        this.addRenderableWidget(b);
    }

    private void sendAction(@Nullable GiantessSummary sel, int actionId, float floatValue,
                            boolean refreshGui, boolean closeAfter) {
        if (sel == null) {
            return;
        }
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SGiantessActionPacket(
                sel.uuid(), actionId, floatValue, refreshGui));
        if (closeAfter && this.minecraft != null) {
            this.minecraft.setScreen(null);
        }
    }

    @Nullable
    private GiantessSummary getSelectedSummary() {
        if (this.selectedUuid != null) {
            for (GiantessSummary s : this.summaries) {
                if (s.uuid().equals(this.selectedUuid)) {
                    return s;
                }
            }
        }
        return this.summaries.isEmpty() ? null : this.summaries.get(0);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(g);

        int left = (this.width - PANEL_W) / 2;
        int top = (this.height - PANEL_H) / 2;

        // 外框与双栏底板
        g.fill(left, top, left + PANEL_W, top + PANEL_H, 0xD8141824);
        g.renderOutline(left, top, PANEL_W, PANEL_H, 0xFF4F5D7A);
        g.fill(left + LEFT_W + 2, top + 6, left + LEFT_W + 3, top + PANEL_H - 6, 0x805C6B8A);

        // 左侧标题
        g.drawString(this.font, String.format("§b已放置巨人 (%d)", this.summaries.size()), left + 10, top + 12, 0xFFFFFF);
        if (this.summaries.isEmpty()) {
            g.drawString(this.font, "§7当前维度暂无巨人", left + 14, top + 46, 0xAAAAAA);
            g.drawString(this.font, "§8请先用刷怪蛋放置", left + 14, top + 60, 0x888888);
        }

        // 右侧选中详情与分段标题
        int rightX = left + LEFT_W + 10;
        GiantessSummary sel = this.getSelectedSummary();
        if (sel != null) {
            String header = String.format("§f%s  §d%.1fx(%d格)  §a[%s]",
                    sel.label(), sel.scale(), Math.round(sel.scale() * 2.0F), sel.getStatusText());
            String coords = String.format("§7(%.0f,%.0f,%.0f) 距%.0fm 步伐:%s 模型:%s",
                    sel.x(), sel.y(), sel.z(), sel.distance(),
                    GiantessDummyEntity.getPaceModeDisplayName(sel.paceMode()),
                    GiantessDummyEntity.getModelPresetDisplayName(sel.modelPreset()));
            g.drawString(this.font, header, rightX, top + 10, 0xFFFFFF);
            g.drawString(this.font, coords, rightX, top + 22, 0xCCCCCC);
        } else {
            g.drawString(this.font, "§7未选中任何巨人实体", rightX, top + 14, 0xAAAAAA);
        }

        g.drawString(this.font, "§e体型调整 (scale)", rightX, top + 38, 0xFFFFFF);
        g.drawString(this.font, "§e模型外观 (默认体素白模)", rightX, top + 71, 0xFFFFFF);
        g.drawString(this.font, "§e步伐模式 (日常自动B / 压迫A需指令)", rightX, top + 104, 0xFFFFFF);
        g.drawString(this.font, "§e生活姿态 (重心物理驱动)", rightX, top + 137, 0xFFFFFF);
        g.drawString(this.font, "§e脚步声传播倍率", rightX, top + 170, 0xFFFFFF);
        g.drawString(this.font, "§e快捷行为执行", rightX, top + 203, 0xFFFFFF);
        g.drawString(this.font, "§e实体管理 (TP / 删除)", rightX, top + 260, 0xFFFFFF);

        super.render(g, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
