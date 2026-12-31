package work.wstudio.gtsandbox.client.gui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import work.wstudio.gtsandbox.client.GiantessPointSelectController;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.network.ModNetwork;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 白色极简多级近距沟通轮盘（客户端界面）：
 * <ul>
 *     <li>{@link #isPauseScreen()} 返回 {@code false}，保留背后巨大娘的实时呼吸与注视；</li>
 *     <li>通透磨砂纯白圆环扇区 + 高精度圆弧插值 + 弹性外扩缓动 + 高对比深炭灰高亮字色；</li>
 *     <li>支持鼠标划动选区、方向键循环切换（带防鼠标抢焦点锁定）、数字键 1~9 直选、左键/回车确认、
 *         右键/退格返回上级或关闭、Esc 直接关闭。</li>
 * </ul>
 */
public class GiantessRadialMenuScreen extends Screen {

    private static final int FULL_CIRCLE_SEGMENTS = 96;          // 整圆圆弧基准分段数（>=72 保持平滑）
    private static final int MIN_SECTOR_SEGMENTS = 16;           // 单扇区最少圆弧细分
    private static final float SECTOR_GAP_DEG = 2.6F;            // 相邻扇区之间的角度缝隙
    private static final float HOVER_EXPAND_PX = 7.5F;           // 高亮扇区弹性外扩半径
    private static final float DEADZONE_RATIO = 0.65F;           // 中心死区与内径比例
    private static final float OPEN_ANIM_DURATION_SEC = 0.14F;   // 打开/切页缩放缓动时长
    private static final float HOVER_LERP_SPEED = 18.0F;         // 扇区外扩帧间插值速率
    private static final double MOUSE_UNLOCK_DIST_PX = 3.0D;     // 键盘选区后恢复鼠标追踪的最小位移
    private static final long RIGHT_CLICK_DEBOUNCE_MS = 180L;    // 刚双击打开时的右键防误关窗口

    private static final int TEXT_DARK_RGB = 0x1B1F26;           // 白底高对比深炭灰文字/图标色
    private static final int TEXT_WHITE_RGB = 0xFFFFFF;          // 未选中扇区纯白文字/图标色
    private static final int TEXT_MUTED_RGB = 0xD8DEE9;          // 次级柔和灰白文字色
    private static final int TEXT_DARK_MUTED_RGB = 0x4A5362;     // 白底次级深灰文字色
    private static final float SOUND_MATCH_EPS = 0.05F;          // 音量预设近似匹配容差

    private static final float[] SOUND_VALUES = {0.0F, 0.5F, 1.0F, 1.5F, 2.5F};
    private static final String[] SOUND_LABEL_KEYS = {
            "gtsandbox.gui.radial.sound.0",
            "gtsandbox.gui.radial.sound.50",
            "gtsandbox.gui.radial.sound.100",
            "gtsandbox.gui.radial.sound.150",
            "gtsandbox.gui.radial.sound.250"
    };

    private record RadialItem(
            String title,
            String description,
            String iconGlyph,
            boolean active,
            boolean isSubmenu,
            Runnable onSelect
    ) {
    }

    private record MenuLevel(String title, Supplier<List<RadialItem>> itemsSupplier) {
    }

    private final UUID targetUuid;
    private final long openedAtMs;
    private final Deque<MenuLevel> menuStack = new ArrayDeque<>();
    private MenuLevel currentLevel;
    private float[] hoverWeights = new float[0];
    private int selectedIndex = -1;
    private boolean hoveredHub = false;

    // 动画与防鼠标抢焦点状态
    private float transitionProgress = 0.0F;
    private long lastFrameNs;
    private boolean keyboardLockedMouse = false;
    private double keyboardMouseAnchorX = 0.0D;
    private double keyboardMouseAnchorY = 0.0D;
    private double lastMouseX = 0.0D;
    private double lastMouseY = 0.0D;
    private boolean mouseInitialized = false;

    public GiantessRadialMenuScreen(UUID targetUuid) {
        super(Component.translatable("gtsandbox.gui.radial.title"));
        this.targetUuid = targetUuid;
        this.openedAtMs = System.currentTimeMillis();
        this.lastFrameNs = System.nanoTime();
        this.currentLevel = new MenuLevel(I18n.get("gtsandbox.gui.radial.home"), this::buildRootItems);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void tick() {
        super.tick();
        if (findTargetGiantess() == null) {
            this.onClose();
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        float dt = computeDeltaSeconds();
        updateMouseTracking(mouseX, mouseY);

        GiantessDummyEntity target = findTargetGiantess();
        if (target == null) {
            this.onClose();
            return;
        }

        List<RadialItem> items = this.currentLevel.itemsSupplier().get();
        ensureHoverWeightsSize(items.size());

        float centerX = this.width * 0.5F;
        float centerY = this.height * 0.5F - (this.height < 260 ? 6.0F : 0.0F);
        float baseOuterR = Mth.clamp(Math.min(this.width, this.height) * 0.33F, 76.0F, 124.0F);
        float baseInnerR = baseOuterR * 0.49F;

        // 1. 更新开屏/切页缓动与鼠标极角高亮
        this.transitionProgress = Math.min(1.0F, this.transitionProgress + dt / OPEN_ANIM_DURATION_SEC);
        float ease = easeOutCubic(this.transitionProgress);
        float animScale = Mth.lerp(ease, 0.82F, 1.0F);
        float menuAlpha = Mth.clamp(ease * 1.15F, 0.0F, 1.0F);

        float innerR = baseInnerR * animScale;
        float outerR = baseOuterR * animScale;

        if (!this.keyboardLockedMouse) {
            updateSelectionFromMouse(mouseX, mouseY, centerX, centerY, innerR, items.size());
        }

        float hoverBlend = 1.0F - (float) Math.exp(-HOVER_LERP_SPEED * dt);
        for (int i = 0; i < items.size(); i++) {
            float goal = (i == this.selectedIndex) ? 1.0F : 0.0F;
            this.hoverWeights[i] = Mth.lerp(hoverBlend, this.hoverWeights[i], goal);
        }

        // 2. 绘制轻柔背景暗层（保持画面中的巨大娘清晰可见）
        int veilAlpha = Math.round(0x28 * menuAlpha);
        graphics.fill(0, 0, this.width, this.height, veilAlpha << 24);
        graphics.flush();

        // 3. 使用 PositionColor Shader 绘制高精度极简纯白圆环扇区与中心圆盘
        Matrix4f matrix = graphics.pose().last().pose();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);

        drawRadialVignette(matrix, centerX, centerY, Math.max(this.width, this.height) * 0.72F, menuAlpha);
        drawSectorsGeometry(matrix, centerX, centerY, innerR, outerR, items, menuAlpha);
        drawCenterHubGeometry(matrix, centerX, centerY, innerR, menuAlpha);

        RenderSystem.enableCull();
        RenderSystem.disableBlend();

        // 4. 绘制扇区图标、标题、子目录箭头与当前状态标记
        drawSectorsContent(graphics, centerX, centerY, innerR, outerR, items, menuAlpha);
        drawCenterHubContent(graphics, target, centerX, centerY, innerR, items, menuAlpha);
        drawActiveDescription(graphics, centerX, centerY + outerR + 14.0F, items, menuAlpha);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            if (System.currentTimeMillis() - this.openedAtMs < RIGHT_CLICK_DEBOUNCE_MS) {
                return true;
            }
            popOrClose();
            return true;
        }

        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            float centerX = this.width * 0.5F;
            float centerY = this.height * 0.5F - (this.height < 260 ? 6.0F : 0.0F);
            float baseOuterR = Mth.clamp(Math.min(this.width, this.height) * 0.33F, 76.0F, 124.0F);
            float innerR = baseOuterR * 0.49F;
            double dist = Math.hypot(mouseX - centerX, mouseY - centerY);

            if (dist <= innerR * DEADZONE_RATIO) {
                popOrClose();
                return true;
            }

            List<RadialItem> items = this.currentLevel.itemsSupplier().get();
            if (!items.isEmpty()) {
                int clickedIdx = computeSectorIndex(mouseX - centerX, mouseY - centerY, items.size());
                this.selectedIndex = clickedIdx;
                activateItem(items.get(clickedIdx));
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            playUiSound(0.55F, 0.85F);
            this.onClose();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_BACKSPACE) {
            popOrClose();
            return true;
        }

        List<RadialItem> items = this.currentLevel.itemsSupplier().get();
        int count = items.size();
        if (count == 0) {
            return super.keyPressed(keyCode, scanCode, modifiers);
        }

        if (keyCode == GLFW.GLFW_KEY_RIGHT || keyCode == GLFW.GLFW_KEY_DOWN) {
            lockMouseForKeyboard();
            int next = (this.selectedIndex < 0) ? 0 : (this.selectedIndex + 1) % count;
            setSelectedIndex(next);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_LEFT || keyCode == GLFW.GLFW_KEY_UP) {
            lockMouseForKeyboard();
            int prev = (this.selectedIndex < 0) ? 0 : Math.floorMod(this.selectedIndex - 1, count);
            setSelectedIndex(prev);
            return true;
        }
        if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_9) {
            int digitIdx = keyCode - GLFW.GLFW_KEY_1;
            if (digitIdx < count) {
                lockMouseForKeyboard();
                setSelectedIndex(digitIdx);
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER
                || keyCode == GLFW.GLFW_KEY_KP_ENTER
                || keyCode == GLFW.GLFW_KEY_SPACE) {
            if (this.selectedIndex >= 0 && this.selectedIndex < count) {
                activateItem(items.get(this.selectedIndex));
            }
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    // ==================== 菜单树构建 ====================

    private List<RadialItem> buildRootItems() {
        GiantessDummyEntity target = findTargetGiantess();
        boolean soundMuted = target != null && target.getFootstepSoundScale() <= 0.001F;
        return List.of(
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.cat.interact"),
                        I18n.get("gtsandbox.gui.radial.cat.interact.desc"),
                        UiIcons.INTERACT,
                        false,
                        true,
                        () -> pushMenu(I18n.get("gtsandbox.gui.radial.cat.interact"), this::buildInteractItems)
                ),
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.cat.move"),
                        I18n.get("gtsandbox.gui.radial.cat.move.desc"),
                        UiIcons.MOVE,
                        false,
                        true,
                        () -> pushMenu(I18n.get("gtsandbox.gui.radial.cat.move"), this::buildMoveItems)
                ),
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.cat.posture"),
                        I18n.get("gtsandbox.gui.radial.cat.posture.desc"),
                        UiIcons.POSTURE,
                        false,
                        true,
                        () -> pushMenu(I18n.get("gtsandbox.gui.radial.cat.posture"), this::buildPostureItems)
                ),
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.cat.attack"),
                        I18n.get("gtsandbox.gui.radial.cat.attack.desc"),
                        UiIcons.RUSH,
                        false,
                        true,
                        () -> pushMenu(I18n.get("gtsandbox.gui.radial.cat.attack"), this::buildAttackItems)
                ),
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.cat.sound_contract"),
                        I18n.get("gtsandbox.gui.radial.cat.sound_contract.desc"),
                        soundMuted ? UiIcons.SOUND_MUTE : UiIcons.SOUND,
                        false,
                        true,
                        () -> pushMenu(I18n.get("gtsandbox.gui.radial.cat.sound_contract"),
                                this::buildSoundContractItems)
                )
        );
    }

    private List<RadialItem> buildInteractItems() {
        GiantessDummyEntity target = findTargetGiantess();
        Minecraft mc = Minecraft.getInstance();
        boolean isHoldingLocalPlayer = target != null
                && mc.player != null
                && target.getGrabbedEntity() == mc.player
                && target.getGrabState() != GiantessDummyEntity.GRAB_IDLE;

        RadialItem shoulderItem = new RadialItem(
                I18n.get("gtsandbox.gui.radial.interact.shoulder"),
                I18n.get("gtsandbox.gui.radial.interact.shoulder.desc"),
                UiIcons.SHOULDER,
                false,
                false,
                () -> sendActionAndClose(ModNetwork.ACTION_PLACE_SHOULDER, 0.0F)
        );

        // 未抓起时保留「捧起」，并将「放到 / 丢到」合并为「抓起」；抓起后再按正常流程选择「放到 / 丢到」
        if (!isHoldingLocalPlayer) {
            return List.of(
                    new RadialItem(
                            I18n.get("gtsandbox.gui.radial.interact.grab"),
                            I18n.get("gtsandbox.gui.radial.interact.grab.desc"),
                            UiIcons.INTERACT,
                            false,
                            false,
                            () -> sendActionAndClose(ModNetwork.ACTION_GRAB, 0.0F)
                    ),
                    new RadialItem(
                            I18n.get("gtsandbox.gui.radial.interact.pickup"),
                            I18n.get("gtsandbox.gui.radial.interact.pickup.desc"),
                            UiIcons.INTERACT,
                            false,
                            false,
                            () -> sendActionAndClose(ModNetwork.ACTION_PICKUP, 0.0F)
                    ),
                    shoulderItem
            );
        }

        RadialItem placeItem = new RadialItem(
                I18n.get("gtsandbox.gui.radial.interact.place"),
                I18n.get("gtsandbox.gui.radial.interact.place.desc"),
                UiIcons.RELEASE,
                false,
                false,
                () -> startPointSelect(GiantessPointSelectController.SelectMode.PLACE)
        );
        RadialItem throwItem = new RadialItem(
                I18n.get("gtsandbox.gui.radial.interact.throw"),
                I18n.get("gtsandbox.gui.radial.interact.throw.desc"),
                UiIcons.THROW,
                false,
                false,
                () -> sendActionAndClose(ModNetwork.ACTION_PREPARE_THROW, 0.0F)
        );

        // 双手捧起态：额外提供「改为单手抓」入口，切换后可方便放下或抛出
        if (!target.isGrabSingleHand()) {
            return List.of(
                    new RadialItem(
                            I18n.get("gtsandbox.gui.radial.interact.switch_single"),
                            I18n.get("gtsandbox.gui.radial.interact.switch_single.desc"),
                            UiIcons.INTERACT,
                            false,
                            false,
                            () -> sendActionAndClose(ModNetwork.ACTION_PICKUP, 0.0F)
                    ),
                    placeItem,
                    throwItem,
                    shoulderItem
            );
        }

        return List.of(placeItem, throwItem, shoulderItem);
    }

    private List<RadialItem> buildMoveItems() {
        GiantessDummyEntity target = findTargetGiantess();
        boolean following = target != null && target.isFollowingPlayer();
        return List.of(
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.move.goto"),
                        I18n.get("gtsandbox.gui.radial.move.goto.desc"),
                        UiIcons.MOVE,
                        false,
                        false,
                        () -> startPointSelect(GiantessPointSelectController.SelectMode.GOTO)
                ),
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.move.rush"),
                        I18n.get("gtsandbox.gui.radial.move.rush.desc"),
                        UiIcons.RUSH,
                        false,
                        false,
                        () -> startPointSelect(GiantessPointSelectController.SelectMode.RUSH)
                ),
                new RadialItem(
                        I18n.get(following
                                ? "gtsandbox.gui.radial.move.follow_stop"
                                : "gtsandbox.gui.radial.move.follow_start"),
                        I18n.get(following
                                ? "gtsandbox.gui.radial.move.follow_stop.desc"
                                : "gtsandbox.gui.radial.move.follow_start.desc"),
                        UiIcons.FOLLOW,
                        following,
                        false,
                        () -> sendActionAndClose(ModNetwork.ACTION_TOGGLE_FOLLOW, 0.0F)
                ),
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.move.stop"),
                        I18n.get("gtsandbox.gui.radial.move.stop.desc"),
                        UiIcons.STOP,
                        false,
                        false,
                        () -> sendActionAndClose(ModNetwork.ACTION_STOP, 0.0F)
                ),
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.move.pace_climb"),
                        I18n.get("gtsandbox.gui.radial.move.pace_climb.desc"),
                        UiIcons.PACE,
                        false,
                        true,
                        () -> pushMenu(I18n.get("gtsandbox.gui.radial.move.pace_climb"), this::buildPaceClimbItems)
                )
        );
    }

    private List<RadialItem> buildPaceClimbItems() {
        GiantessDummyEntity target = findTargetGiantess();
        int pace = target != null ? target.getPaceMode() : GiantessDummyEntity.PACE_AUTO;
        return List.of(
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.pace.walk"),
                        I18n.get("gtsandbox.gui.radial.pace.walk.desc"),
                        UiIcons.PACE,
                        pace == GiantessDummyEntity.PACE_WALK,
                        false,
                        () -> sendActionAndClose(ModNetwork.ACTION_SET_PACE, GiantessDummyEntity.PACE_WALK)
                ),
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.pace.jog"),
                        I18n.get("gtsandbox.gui.radial.pace.jog.desc"),
                        UiIcons.RUSH,
                        pace == GiantessDummyEntity.PACE_JOG,
                        false,
                        () -> sendActionAndClose(ModNetwork.ACTION_SET_PACE, GiantessDummyEntity.PACE_JOG)
                ),
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.pace.climb"),
                        I18n.get("gtsandbox.gui.radial.pace.climb.desc"),
                        UiIcons.CLIMB,
                        false,
                        false,
                        () -> sendActionAndClose(ModNetwork.ACTION_CLIMB, 0.0F)
                )
        );
    }

    private List<RadialItem> buildPostureItems() {
        GiantessDummyEntity target = findTargetGiantess();
        int posture = target != null ? target.getPosture() : GiantessDummyEntity.POSTURE_STANDING;
        return List.of(
                postureItem(
                        I18n.get("gtsandbox.gui.radial.posture.standing"),
                        I18n.get("gtsandbox.gui.radial.posture.standing.desc"),
                        GiantessDummyEntity.POSTURE_STANDING, posture),
                postureItem(
                        I18n.get("gtsandbox.gui.radial.posture.sitting"),
                        I18n.get("gtsandbox.gui.radial.posture.sitting.desc"),
                        GiantessDummyEntity.POSTURE_SITTING, posture),
                postureItem(
                        I18n.get("gtsandbox.gui.radial.posture.kneeling"),
                        I18n.get("gtsandbox.gui.radial.posture.kneeling.desc"),
                        GiantessDummyEntity.POSTURE_KNEELING, posture),
                postureItem(
                        I18n.get("gtsandbox.gui.radial.posture.lying"),
                        I18n.get("gtsandbox.gui.radial.posture.lying.desc"),
                        GiantessDummyEntity.POSTURE_LYING, posture),
                postureItem(
                        I18n.get("gtsandbox.gui.radial.posture.sleep"),
                        I18n.get("gtsandbox.gui.radial.posture.sleep.desc"),
                        GiantessDummyEntity.POSTURE_CURL_SLEEP, posture)
        );
    }

    private RadialItem postureItem(String title, String desc, int postureId, int currentPosture) {
        return new RadialItem(
                title,
                desc,
                UiIcons.POSTURE,
                postureId == currentPosture,
                false,
                () -> sendActionAndClose(ModNetwork.ACTION_SET_POSTURE, postureId)
        );
    }

    private List<RadialItem> buildAttackItems() {
        return List.of(
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.attack.stomp"),
                        I18n.get("gtsandbox.gui.radial.attack.stomp.desc"),
                        UiIcons.RUSH,
                        false,
                        false,
                        () -> startPointSelect(GiantessPointSelectController.SelectMode.STOMP)
                ),
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.attack.crush"),
                        I18n.get("gtsandbox.gui.radial.attack.crush.desc"),
                        UiIcons.RUSH,
                        false,
                        false,
                        () -> startPointSelect(GiantessPointSelectController.SelectMode.CRUSH)
                ),
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.attack.palm"),
                        I18n.get("gtsandbox.gui.radial.attack.palm.desc"),
                        UiIcons.INTERACT,
                        false,
                        false,
                        () -> startPointSelect(GiantessPointSelectController.SelectMode.PALM_SLAM)
                )
        );
    }

    private List<RadialItem> buildSoundContractItems() {
        GiantessDummyEntity target = findTargetGiantess();
        Minecraft mc = Minecraft.getInstance();
        boolean isOwner = target != null && mc.player != null && target.isOwner(mc.player);
        boolean soundMuted = target != null && target.getFootstepSoundScale() <= 0.001F;
        return List.of(
                new RadialItem(
                        I18n.get("gtsandbox.gui.radial.sound.title"),
                        I18n.get("gtsandbox.gui.radial.sound.desc"),
                        soundMuted ? UiIcons.SOUND_MUTE : UiIcons.SOUND,
                        false,
                        true,
                        () -> pushMenu(I18n.get("gtsandbox.gui.radial.sound.title"), this::buildSoundItems)
                ),
                new RadialItem(
                        I18n.get(isOwner
                                ? "gtsandbox.gui.radial.contract.owned"
                                : "gtsandbox.gui.radial.contract.claim"),
                        I18n.get(isOwner
                                ? "gtsandbox.gui.radial.contract.owned.desc"
                                : "gtsandbox.gui.radial.contract.claim.desc"),
                        UiIcons.CONFIRM,
                        isOwner,
                        false,
                        () -> sendActionAndClose(ModNetwork.ACTION_CLAIM_OWNER, 0.0F)
                )
        );
    }

    private List<RadialItem> buildSoundItems() {
        GiantessDummyEntity target = findTargetGiantess();
        float currentSound = target != null ? target.getFootstepSoundScale() : 1.0F;
        RadialItem[] items = new RadialItem[SOUND_VALUES.length];
        for (int i = 0; i < SOUND_VALUES.length; i++) {
            float volume = SOUND_VALUES[i];
            boolean matched = Math.abs(currentSound - volume) < SOUND_MATCH_EPS;
            String glyph = volume <= 0.001F ? UiIcons.SOUND_MUTE : UiIcons.SOUND;
            items[i] = new RadialItem(
                    I18n.get(SOUND_LABEL_KEYS[i]),
                    I18n.get("gtsandbox.gui.radial.sound.set_desc",
                            String.format(java.util.Locale.ROOT, "%.0f", volume * 100.0F)),
                    glyph,
                    matched,
                    false,
                    () -> sendActionAndClose(ModNetwork.ACTION_SET_SOUND, volume)
            );
        }
        return List.of(items);
    }

    // ==================== 导航与指令分发 ====================

    private void pushMenu(String title, Supplier<List<RadialItem>> supplier) {
        this.menuStack.push(this.currentLevel);
        this.currentLevel = new MenuLevel(title, supplier);
        resetLevelTransition();
        playUiSound(0.60F, 1.28F);
    }

    private void popOrClose() {
        if (this.menuStack.isEmpty()) {
            playUiSound(0.55F, 0.85F);
            this.onClose();
            return;
        }
        this.currentLevel = this.menuStack.pop();
        resetLevelTransition();
        playUiSound(0.55F, 0.92F);
    }

    private void resetLevelTransition() {
        this.selectedIndex = -1;
        this.hoveredHub = false;
        this.transitionProgress = 0.0F;
        this.hoverWeights = new float[0];
    }

    private void activateItem(RadialItem item) {
        if (item.isSubmenu()) {
            item.onSelect().run();
            return;
        }
        playUiSound(0.65F, 1.18F);
        item.onSelect().run();
    }

    private void sendActionAndClose(int actionId, float value) {
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SRadialCommandPacket(this.targetUuid, actionId, value));
        this.onClose();
    }

    private void startPointSelect(GiantessPointSelectController.SelectMode mode) {
        this.onClose();
        GiantessPointSelectController.startSelection(this.targetUuid, mode);
    }

    private void setSelectedIndex(int index) {
        if (index != this.selectedIndex) {
            this.selectedIndex = index;
            this.hoveredHub = false;
            if (index >= 0) {
                playUiSound(0.24F, 1.48F);
            }
        }
    }

    private void lockMouseForKeyboard() {
        this.keyboardLockedMouse = true;
        this.keyboardMouseAnchorX = this.lastMouseX;
        this.keyboardMouseAnchorY = this.lastMouseY;
    }

    private void updateMouseTracking(int mouseX, int mouseY) {
        if (!this.mouseInitialized) {
            this.mouseInitialized = true;
            this.lastMouseX = mouseX;
            this.lastMouseY = mouseY;
            return;
        }
        this.lastMouseX = mouseX;
        this.lastMouseY = mouseY;
        if (this.keyboardLockedMouse) {
            double moveDist = Math.hypot(mouseX - this.keyboardMouseAnchorX, mouseY - this.keyboardMouseAnchorY);
            if (moveDist > MOUSE_UNLOCK_DIST_PX) {
                this.keyboardLockedMouse = false;
            }
        }
    }

    private void updateSelectionFromMouse(int mouseX, int mouseY, float centerX, float centerY,
                                          float innerR, int count) {
        double dx = mouseX - centerX;
        double dy = mouseY - centerY;
        double dist = Math.hypot(dx, dy);
        if (dist <= innerR * DEADZONE_RATIO) {
            this.hoveredHub = true;
            this.selectedIndex = -1;
            return;
        }
        this.hoveredHub = false;
        if (count > 0) {
            setSelectedIndex(computeSectorIndex(dx, dy, count));
        }
    }

    private static int computeSectorIndex(double dx, double dy, int count) {
        if (count <= 1) {
            return 0;
        }
        double angle = Math.atan2(dy, dx);
        double step = (Math.PI * 2.0D) / count;
        double shifted = angle - (-Math.PI * 0.5D - step * 0.5D);
        double wrapped = ((shifted % (Math.PI * 2.0D)) + (Math.PI * 2.0D)) % (Math.PI * 2.0D);
        return Mth.clamp((int) Math.floor(wrapped / step), 0, count - 1);
    }

    private void ensureHoverWeightsSize(int size) {
        if (this.hoverWeights.length != size) {
            this.hoverWeights = new float[size];
        }
    }

    private float computeDeltaSeconds() {
        long nowNs = System.nanoTime();
        float dt = (nowNs - this.lastFrameNs) / 1_000_000_000.0F;
        this.lastFrameNs = nowNs;
        return Mth.clamp(dt, 0.0F, 0.05F);
    }

    private static float easeOutCubic(float t) {
        float inv = 1.0F - Mth.clamp(t, 0.0F, 1.0F);
        return 1.0F - inv * inv * inv;
    }

    @Nullable
    private GiantessDummyEntity findTargetGiantess() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof GiantessDummyEntity giantess
                    && giantess.isAlive()
                    && this.targetUuid.equals(giantess.getUUID())) {
                return giantess;
            }
        }
        return null;
    }

    private static void playUiSound(float volume, float pitch) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), volume, pitch);
        }
    }

    // ==================== 高精度几何绘制 ====================

    private void drawRadialVignette(Matrix4f matrix, float cx, float cy, float radius, float alphaMul) {
        BufferBuilder buffer = Tesselator.getInstance().getBuilder();
        buffer.begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        float outerAlpha = 0.24F * alphaMul;
        float step = (float) (Math.PI * 2.0D / FULL_CIRCLE_SEGMENTS);
        for (int i = 0; i < FULL_CIRCLE_SEGMENTS; i++) {
            float a0 = i * step;
            float a1 = (i + 1) * step;
            buffer.vertex(matrix, cx, cy, 0.0F).color(0.0F, 0.0F, 0.0F, 0.0F).endVertex();
            buffer.vertex(matrix, cx + Mth.cos(a0) * radius, cy + Mth.sin(a0) * radius, 0.0F)
                    .color(0.0F, 0.0F, 0.0F, outerAlpha).endVertex();
            buffer.vertex(matrix, cx + Mth.cos(a1) * radius, cy + Mth.sin(a1) * radius, 0.0F)
                    .color(0.0F, 0.0F, 0.0F, outerAlpha).endVertex();
        }
        BufferUploader.drawWithShader(buffer.end());
    }

    private void drawSectorsGeometry(Matrix4f matrix, float cx, float cy, float innerR, float outerR,
                                     List<RadialItem> items, float menuAlpha) {
        int count = items.size();
        if (count == 0) {
            return;
        }
        double step = (Math.PI * 2.0D) / count;
        double gapRad = count > 1 ? Math.toRadians(SECTOR_GAP_DEG) : 0.0D;
        int segments = Math.max(MIN_SECTOR_SEGMENTS, Math.round((float) FULL_CIRCLE_SEGMENTS / count));

        BufferBuilder buffer = Tesselator.getInstance().getBuilder();
        buffer.begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);

        for (int i = 0; i < count; i++) {
            float hover = this.hoverWeights[i];
            float startAng = (float) (-Math.PI * 0.5D + i * step - step * 0.5D + gapRad * 0.5D);
            float endAng = (float) (-Math.PI * 0.5D + i * step + step * 0.5D - gapRad * 0.5D);

            float expand = hover * HOVER_EXPAND_PX;
            float rIn = innerR + expand * 0.22F;
            float rOut = outerR + expand;

            // 1. 轻柔深色磨砂底衬（保证明亮天空背景下纯白扇区边缘依然清晰）
            float glassAlpha = Mth.lerp(hover, 0.30F, 0.05F) * menuAlpha;
            emitRingSector(buffer, matrix, cx, cy, rIn, rOut, startAng, endAng, segments,
                    0.07F, 0.09F, 0.13F, glassAlpha);

            // 2. 高亮扇区外围柔光晕
            if (hover > 0.02F) {
                emitRingSectorGradient(buffer, matrix, cx, cy, rOut, rOut + 4.5F * hover,
                        startAng, endAng, segments,
                        1.0F, 1.0F, 1.0F, 0.28F * hover * menuAlpha,
                        1.0F, 1.0F, 1.0F, 0.0F);
            }

            // 3. 通透磨砂纯白主体（未选中 alpha~0.21，高亮纯白 alpha~0.90）
            float bodyAlpha = Mth.lerp(hover, 0.21F, 0.90F) * menuAlpha;
            emitRingSector(buffer, matrix, cx, cy, rIn, rOut, startAng, endAng, segments,
                    1.0F, 1.0F, 1.0F, bodyAlpha);

            // 4. 极细纯白内外弧描边与侧边分界线
            float outerBorderThick = Mth.lerp(hover, 1.05F, 1.85F);
            float outerBorderAlpha = Mth.lerp(hover, 0.56F, 0.98F) * menuAlpha;
            emitRingSector(buffer, matrix, cx, cy, rOut - outerBorderThick, rOut,
                    startAng, endAng, segments, 1.0F, 1.0F, 1.0F, outerBorderAlpha);

            float innerBorderThick = Mth.lerp(hover, 0.95F, 1.25F);
            float innerBorderAlpha = Mth.lerp(hover, 0.50F, 0.95F) * menuAlpha;
            emitRingSector(buffer, matrix, cx, cy, rIn, rIn + innerBorderThick,
                    startAng, endAng, segments, 1.0F, 1.0F, 1.0F, innerBorderAlpha);

            if (count > 1) {
                float sideAlpha = Mth.lerp(hover, 0.42F, 0.90F) * menuAlpha;
                emitRadialEdge(buffer, matrix, cx, cy, rIn, rOut, startAng, 0.95F, 1.0F, 1.0F, 1.0F, sideAlpha);
                emitRadialEdge(buffer, matrix, cx, cy, rIn, rOut, endAng, 0.95F, 1.0F, 1.0F, 1.0F, sideAlpha);
            }

            // 5. 当前已激活状态（姿态/步态/音量/跟随/契约）内侧极简菱形标记
            if (items.get(i).active()) {
                float midAng = (startAng + endAng) * 0.5F;
                float pipR = rIn + 6.5F;
                float px = cx + Mth.cos(midAng) * pipR;
                float py = cy + Mth.sin(midAng) * pipR;
                float pipColor = hover > 0.48F ? 0.11F : 1.0F;
                emitDiamond(buffer, matrix, px, py, 2.7F, pipColor, pipColor, pipColor, 0.95F * menuAlpha);
            }
        }

        BufferUploader.drawWithShader(buffer.end());
    }

    private void drawCenterHubGeometry(Matrix4f matrix, float cx, float cy, float innerR, float menuAlpha) {
        float hubR = Math.max(18.0F, innerR - 4.0F);
        float hoverHubAlpha = this.hoveredHub ? 0.88F : 0.18F;
        float glassHubAlpha = this.hoveredHub ? 0.08F : 0.34F;

        BufferBuilder buffer = Tesselator.getInstance().getBuilder();
        buffer.begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);

        emitDisc(buffer, matrix, cx, cy, hubR, FULL_CIRCLE_SEGMENTS,
                0.06F, 0.08F, 0.12F, glassHubAlpha * menuAlpha);
        emitDisc(buffer, matrix, cx, cy, hubR, FULL_CIRCLE_SEGMENTS,
                1.0F, 1.0F, 1.0F, hoverHubAlpha * menuAlpha);
        emitRingSector(buffer, matrix, cx, cy, hubR - 1.2F, hubR,
                0.0F, (float) (Math.PI * 2.0D), FULL_CIRCLE_SEGMENTS,
                1.0F, 1.0F, 1.0F, (this.hoveredHub ? 0.98F : 0.66F) * menuAlpha);

        // 中心常驻返回图标（↩）：子菜单返回上一级，根菜单关闭轮盘
        float backIconY = cy + Math.max(19.5F, Math.min(23.5F, hubR * 0.52F));
        float backIconScale = Mth.clamp(hubR / 44.0F, 0.78F, 1.05F);
        float iconRgb = this.hoveredHub ? 0.11F : 1.0F;
        float iconAlpha = (this.hoveredHub ? 0.96F : (this.menuStack.isEmpty() ? 0.76F : 0.92F)) * menuAlpha;
        emitReturnIcon(buffer, matrix, cx, backIconY, backIconScale, iconRgb, iconRgb, iconRgb, iconAlpha);

        BufferUploader.drawWithShader(buffer.end());
    }

    /**
     * 绘制矢量折返箭头图标（↩），与纯白磨砂圆环几何风格保持一致。
     */
    private static void emitReturnIcon(BufferBuilder buffer, Matrix4f matrix,
                                       float cx, float cy, float scale,
                                       float r, float g, float b, float a) {
        float halfThick = 0.65F * scale;
        float arcR = 2.4F * scale;
        float arcCx = cx + 2.0F * scale;
        float leftTailX = cx - 3.8F * scale;
        float topShaftEndX = cx - 2.6F * scale;

        // 1. 下横杆
        emitSegmentQuad(buffer, matrix, leftTailX, cy + arcR, arcCx, cy + arcR, halfThick, r, g, b, a);

        // 2. 右侧半圆弧（从底部 +90° 顺时针绕至顶部 -90°）
        int arcSegments = 12;
        float step = (float) (-Math.PI / arcSegments);
        for (int i = 0; i < arcSegments; i++) {
            float a0 = (float) (Math.PI * 0.5D) + i * step;
            float a1 = a0 + step;
            float cos0 = Mth.cos(a0);
            float sin0 = Mth.sin(a0);
            float cos1 = Mth.cos(a1);
            float sin1 = Mth.sin(a1);
            float rIn = arcR - halfThick;
            float rOut = arcR + halfThick;

            float ix0 = arcCx + cos0 * rIn;
            float iy0 = cy + sin0 * rIn;
            float ox0 = arcCx + cos0 * rOut;
            float oy0 = cy + sin0 * rOut;
            float ix1 = arcCx + cos1 * rIn;
            float iy1 = cy + sin1 * rIn;
            float ox1 = arcCx + cos1 * rOut;
            float oy1 = cy + sin1 * rOut;

            buffer.vertex(matrix, ix0, iy0, 0.0F).color(r, g, b, a).endVertex();
            buffer.vertex(matrix, ox0, oy0, 0.0F).color(r, g, b, a).endVertex();
            buffer.vertex(matrix, ox1, oy1, 0.0F).color(r, g, b, a).endVertex();

            buffer.vertex(matrix, ix0, iy0, 0.0F).color(r, g, b, a).endVertex();
            buffer.vertex(matrix, ox1, oy1, 0.0F).color(r, g, b, a).endVertex();
            buffer.vertex(matrix, ix1, iy1, 0.0F).color(r, g, b, a).endVertex();
        }

        // 3. 上横杆
        emitSegmentQuad(buffer, matrix, topShaftEndX, cy - arcR, arcCx, cy - arcR, halfThick, r, g, b, a);

        // 4. 左向三角箭头
        float tipX = cx - 5.2F * scale;
        float baseX = cx - 2.3F * scale;
        float arrowY = cy - arcR;
        float arrowHalfH = 2.3F * scale;
        buffer.vertex(matrix, tipX, arrowY, 0.0F).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, baseX, arrowY - arrowHalfH, 0.0F).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, baseX, arrowY + arrowHalfH, 0.0F).color(r, g, b, a).endVertex();
    }

    private static void emitSegmentQuad(BufferBuilder buffer, Matrix4f matrix,
                                        float x0, float y0, float x1, float y1,
                                        float halfThick, float r, float g, float b, float a) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float len = (float) Math.hypot(dx, dy);
        if (len < 1.0E-4F) {
            return;
        }
        float nx = (-dy / len) * halfThick;
        float ny = (dx / len) * halfThick;
        buffer.vertex(matrix, x0 - nx, y0 - ny, 0.0F).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, x1 - nx, y1 - ny, 0.0F).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, x1 + nx, y1 + ny, 0.0F).color(r, g, b, a).endVertex();

        buffer.vertex(matrix, x0 - nx, y0 - ny, 0.0F).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, x1 + nx, y1 + ny, 0.0F).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, x0 + nx, y0 + ny, 0.0F).color(r, g, b, a).endVertex();
    }

    private static void emitDisc(BufferBuilder buffer, Matrix4f matrix, float cx, float cy, float radius,
                                 int segments, float r, float g, float b, float a) {
        float step = (float) (Math.PI * 2.0D / segments);
        for (int i = 0; i < segments; i++) {
            float a0 = i * step;
            float a1 = (i + 1) * step;
            buffer.vertex(matrix, cx, cy, 0.0F).color(r, g, b, a).endVertex();
            buffer.vertex(matrix, cx + Mth.cos(a0) * radius, cy + Mth.sin(a0) * radius, 0.0F)
                    .color(r, g, b, a).endVertex();
            buffer.vertex(matrix, cx + Mth.cos(a1) * radius, cy + Mth.sin(a1) * radius, 0.0F)
                    .color(r, g, b, a).endVertex();
        }
    }

    private static void emitRingSector(BufferBuilder buffer, Matrix4f matrix,
                                       float cx, float cy, float rIn, float rOut,
                                       float startAng, float endAng, int segments,
                                       float r, float g, float b, float a) {
        emitRingSectorGradient(buffer, matrix, cx, cy, rIn, rOut, startAng, endAng, segments,
                r, g, b, a, r, g, b, a);
    }

    private static void emitRingSectorGradient(BufferBuilder buffer, Matrix4f matrix,
                                               float cx, float cy, float rIn, float rOut,
                                               float startAng, float endAng, int segments,
                                               float r0, float g0, float b0, float a0,
                                               float r1, float g1, float b1, float a1) {
        float step = (endAng - startAng) / segments;
        for (int i = 0; i < segments; i++) {
            float ang0 = startAng + i * step;
            float ang1 = ang0 + step;
            float cos0 = Mth.cos(ang0);
            float sin0 = Mth.sin(ang0);
            float cos1 = Mth.cos(ang1);
            float sin1 = Mth.sin(ang1);

            float ix0 = cx + cos0 * rIn;
            float iy0 = cy + sin0 * rIn;
            float ox0 = cx + cos0 * rOut;
            float oy0 = cy + sin0 * rOut;
            float ix1 = cx + cos1 * rIn;
            float iy1 = cy + sin1 * rIn;
            float ox1 = cx + cos1 * rOut;
            float oy1 = cy + sin1 * rOut;

            buffer.vertex(matrix, ix0, iy0, 0.0F).color(r0, g0, b0, a0).endVertex();
            buffer.vertex(matrix, ox0, oy0, 0.0F).color(r1, g1, b1, a1).endVertex();
            buffer.vertex(matrix, ox1, oy1, 0.0F).color(r1, g1, b1, a1).endVertex();

            buffer.vertex(matrix, ix0, iy0, 0.0F).color(r0, g0, b0, a0).endVertex();
            buffer.vertex(matrix, ox1, oy1, 0.0F).color(r1, g1, b1, a1).endVertex();
            buffer.vertex(matrix, ix1, iy1, 0.0F).color(r0, g0, b0, a0).endVertex();
        }
    }

    private static void emitRadialEdge(BufferBuilder buffer, Matrix4f matrix,
                                       float cx, float cy, float rIn, float rOut,
                                       float angle, float thickness,
                                       float r, float g, float b, float a) {
        float cos = Mth.cos(angle);
        float sin = Mth.sin(angle);
        float nx = -sin * (thickness * 0.5F);
        float ny = cos * (thickness * 0.5F);

        float x0 = cx + cos * rIn;
        float y0 = cy + sin * rIn;
        float x1 = cx + cos * rOut;
        float y1 = cy + sin * rOut;

        buffer.vertex(matrix, x0 - nx, y0 - ny, 0.0F).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, x1 - nx, y1 - ny, 0.0F).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, x1 + nx, y1 + ny, 0.0F).color(r, g, b, a).endVertex();

        buffer.vertex(matrix, x0 - nx, y0 - ny, 0.0F).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, x1 + nx, y1 + ny, 0.0F).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, x0 + nx, y0 + ny, 0.0F).color(r, g, b, a).endVertex();
    }

    private static void emitDiamond(BufferBuilder buffer, Matrix4f matrix, float cx, float cy,
                                    float halfSize, float r, float g, float b, float a) {
        buffer.vertex(matrix, cx, cy - halfSize, 0.0F).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, cx + halfSize, cy, 0.0F).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, cx, cy + halfSize, 0.0F).color(r, g, b, a).endVertex();

        buffer.vertex(matrix, cx, cy - halfSize, 0.0F).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, cx, cy + halfSize, 0.0F).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, cx - halfSize, cy, 0.0F).color(r, g, b, a).endVertex();
    }

    // ==================== 文案与图标渲染 ====================

    private void drawSectorsContent(GuiGraphics graphics, float cx, float cy, float innerR, float outerR,
                                    List<RadialItem> items, float menuAlpha) {
        int count = items.size();
        double step = (Math.PI * 2.0D) / count;
        int alphaBits = Mth.clamp(Math.round(menuAlpha * 255.0F), 16, 255) << 24;
        float textScale = outerR < 96.0F ? 0.84F : 0.96F;

        for (int i = 0; i < count; i++) {
            RadialItem item = items.get(i);
            float hover = this.hoverWeights[i];
            float expand = hover * HOVER_EXPAND_PX;
            float midR = (innerR + expand * 0.22F + outerR + expand) * 0.5F + (item.active() ? 2.0F : 0.0F);
            float midAng = (float) (-Math.PI * 0.5D + i * step);

            float labelX = cx + Mth.cos(midAng) * midR;
            float labelY = cy + Mth.sin(midAng) * midR;

            boolean darkInk = hover > 0.48F;
            int rgb = darkInk ? TEXT_DARK_RGB : TEXT_WHITE_RGB;
            boolean dropShadow = !darkInk;

            Component iconComp = SilverKeyIcons.icon(item.iconGlyph(), rgb);
            String titleStr = item.isSubmenu() ? (item.title() + " ›") : item.title();
            Component titleComp = SilverKeyIcons.text(titleStr);

            int iconW = this.font.width(iconComp);
            int titleW = this.font.width(titleComp);

            graphics.pose().pushPose();
            graphics.pose().translate(labelX, labelY, 0.0F);
            graphics.pose().scale(textScale, textScale, 1.0F);
            graphics.drawString(this.font, iconComp, -iconW / 2, -9, alphaBits | rgb, dropShadow);
            graphics.drawString(this.font, titleComp, -titleW / 2, 2, alphaBits | rgb, dropShadow);
            graphics.pose().popPose();
        }
    }

    private void drawCenterHubContent(GuiGraphics graphics, GiantessDummyEntity target,
                                      float cx, float cy, float innerR,
                                      List<RadialItem> items, float menuAlpha) {
        int alphaBits = Mth.clamp(Math.round(menuAlpha * 255.0F), 16, 255) << 24;
        boolean darkInk = this.hoveredHub;
        int mainRgb = darkInk ? TEXT_DARK_RGB : TEXT_WHITE_RGB;
        int subRgb = darkInk ? TEXT_DARK_MUTED_RGB : TEXT_MUTED_RGB;
        boolean dropShadow = !darkInk;

        String entityLabel = formatTargetTitle(target);
        String middleTitle;
        if (this.hoveredHub && !this.menuStack.isEmpty()) {
            middleTitle = I18n.get("gtsandbox.gui.radial.hub.back");
        } else if (this.selectedIndex >= 0 && this.selectedIndex < items.size()) {
            middleTitle = items.get(this.selectedIndex).title();
        } else {
            middleTitle = I18n.get(this.menuStack.isEmpty()
                    ? "gtsandbox.gui.radial.hub.choose_category"
                    : "gtsandbox.gui.radial.hub.choose_action");
        }
        String breadcrumb = buildBreadcrumb();

        float maxHubTextW = Math.max(40.0F, (innerR - 9.0F) * 1.9F);
        float nameScale = computeFitScale(entityLabel, maxHubTextW, 0.80F);
        float titleScale = computeFitScale(middleTitle, maxHubTextW, 1.00F);
        float crumbScale = computeFitScale(breadcrumb, maxHubTextW, 0.72F);

        drawScaledCenteredText(graphics, entityLabel, cx, cy - 18.0F, nameScale, alphaBits | subRgb, dropShadow);
        drawScaledCenteredText(graphics, middleTitle, cx, cy - 6.0F, titleScale, alphaBits | mainRgb, dropShadow);
        drawScaledCenteredText(graphics, breadcrumb, cx, cy + 7.0F, crumbScale, alphaBits | subRgb, dropShadow);
    }

    private void drawActiveDescription(GuiGraphics graphics, float cx, float y,
                                       List<RadialItem> items, float menuAlpha) {
        String text = null;
        if (this.hoveredHub && !this.menuStack.isEmpty()) {
            text = I18n.get("gtsandbox.gui.radial.hub.back_hint");
        } else if (this.selectedIndex >= 0 && this.selectedIndex < items.size()) {
            text = items.get(this.selectedIndex).description();
        }
        if (text == null || text.isEmpty() || y > this.height - 12.0F) {
            return;
        }
        int alphaBits = Mth.clamp(Math.round(menuAlpha * 230.0F), 16, 255) << 24;
        int w = this.font.width(text);
        graphics.drawString(this.font, SilverKeyIcons.text(text), Math.round(cx - w * 0.5F), Math.round(y),
                alphaBits | TEXT_WHITE_RGB, true);
    }

    private void drawScaledCenteredText(GuiGraphics graphics, String text, float cx, float cy,
                                        float scale, int color, boolean dropShadow) {
        int textW = this.font.width(text);
        graphics.pose().pushPose();
        graphics.pose().translate(cx, cy, 0.0F);
        graphics.pose().scale(scale, scale, 1.0F);
        graphics.drawString(this.font, SilverKeyIcons.text(text), -textW / 2, 0, color, dropShadow);
        graphics.pose().popPose();
    }

    private float computeFitScale(String text, float maxWidth, float preferredScale) {
        int w = this.font.width(text);
        if (w <= 0) {
            return preferredScale;
        }
        return Math.min(preferredScale, maxWidth / w);
    }

    private String formatTargetTitle(GiantessDummyEntity target) {
        String scaleStr = String.format(java.util.Locale.ROOT, "%.0f", target.getGiantessScale());
        if (target.hasCustomName() && target.getCustomName() != null) {
            return String.format("%s(%sx)", target.getCustomName().getString(), scaleStr);
        }
        return I18n.get("gtsandbox.common.giantess_scale", scaleStr);
    }

    private String buildBreadcrumb() {
        if (this.menuStack.isEmpty()) {
            return this.currentLevel.title();
        }
        StringBuilder sb = new StringBuilder();
        Object[] stackArray = this.menuStack.toArray();
        for (int i = stackArray.length - 1; i >= 0; i--) {
            MenuLevel level = (MenuLevel) stackArray[i];
            sb.append(level.title()).append(" › ");
        }
        sb.append(this.currentLevel.title());
        return sb.toString();
    }
}
