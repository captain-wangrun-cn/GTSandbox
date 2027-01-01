package work.wstudio.gtsandbox.client;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.api.sound.GiantessSoundResolver;
import work.wstudio.gtsandbox.api.sound.GiantessSoundSlot;
import work.wstudio.gtsandbox.client.gui.KeyHintHudCard;
import work.wstudio.gtsandbox.client.gui.KeyHintHudCard.KeyHintRow;
import work.wstudio.gtsandbox.client.gui.SilverKeyIcons;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.model.GiantessModelCatalog;
import work.wstudio.gtsandbox.network.ModNetwork;
import work.wstudio.gtsandbox.physics.BodyClimbStateRegistry;
import work.wstudio.gtsandbox.physics.GiantessObbCollisionManager;
import work.wstudio.gtsandbox.physics.GiantessObbRig;
import work.wstudio.gtsandbox.physics.OrientedBox;

import java.util.List;

/**
 * 玩家攀爬巨娘身体系统（旺达与巨像式 3D 旋转 OBB 全身自由攀爬）：
 * <ul>
 *   <li>面向巨娘任意垂面/陡坡部位（小腿、大腿、衣摆、躯干、手臂、脸侧）贴近时显示提示，
 *       双击空格即可自然抓附开爬；从身旁路过不面向她时绝不误触吸附！</li>
 *   <li>支持在巨娘行走、转身、挥手、坐起等动态动作中通过 {@code prevObb -> currObb} 精确局部空间随动携带；</li>
 *   <li>键位直观顺手：双击空格抓附起攀 / W 上爬（低头俯视时顺势下爬）· S 下爬 / A·D 绕身横移 /
 *       Ctrl(疾跑键) 加速 / 空格 蹬身跳离（配 S 向后大跳）/ Shift 单按松手脱离；松开方向键自动稳稳停驻！</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessBodyClimbManager {

    private static final double LATCH_DETECT_DIST = 0.92D;      // 起攀与提示探测距离（玩家半宽 0.30，外留 ~0.62 格缓冲防抖）
    private static final double KEEP_CLIMB_DIST = 1.75D;        // 攀爬中保持吸附距离（容忍凸出腰带/裙摆/动作位移）
    private static final double FALLBACK_CLIMB_DIST = 2.05D;    // 绕棱兜底探测距离
    private static final double SURFACE_STANDOFF = 0.40D;
    private static final double LATCH_FACING_DOT = 0.20D;       // 面向表面最小点积（约 ±78°，斜看更好触发提示）
    private static final long DOUBLE_SPACE_WINDOW_MS = 480L;    // 双击空格开始攀爬时间窗
    private static final int MAX_LOST_SURFACE_TICKS = 4;        // 短暂脱离 OBB 缝隙的容错帧数（避免瞬间断攀）

    private static boolean climbing = false;
    private static int climbedGiantessId = -1;
    @Nullable
    private static String climbedPartId = null;
    private static int relatchCooldown = 0;
    private static int lostSurfaceTicks = 0;
    private static int syncTickCounter = 0;
    private static float climbPhase = 0.0F;
    private static float lastSoundPhase = 0.0F;
    private static float climbSurfaceYaw = 0.0F;
    private static float climbSurfacePitch = 0.0F;
    private static float climbMoveIntensity = 0.0F;
    private static float climbLateralRatio = 0.0F;
    private static Vec3 smoothedNormal = new Vec3(0.0D, 0.0D, -1.0D);
    private static boolean prevShiftDown = false;
    private static boolean prevJumpDown = false;
    private static long lastJumpTapMs = 0L;
    private static boolean prevFlying = false;
    private static boolean showClimbPrompt = false;

    private GiantessBodyClimbManager() {
    }

    public static boolean isLocalClimbing() {
        return climbing;
    }

    public static boolean isShowingHud() {
        return climbing || showClimbPrompt;
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        climbing = false;
        climbedGiantessId = -1;
        climbedPartId = null;
        relatchCooldown = 0;
        lostSurfaceTicks = 0;
        climbSurfacePitch = 0.0F;
        climbMoveIntensity = 0.0F;
        climbLateralRatio = 0.0F;
        smoothedNormal = new Vec3(0.0D, 0.0D, -1.0D);
        prevShiftDown = false;
        prevJumpDown = false;
        lastJumpTapMs = 0L;
        prevFlying = false;
        showClimbPrompt = false;
        BodyClimbStateRegistry.clearClient();
    }

    /**
     * 在屏幕右下角绘制统一风格的攀爬 HUD 提示卡片（贴近准备起攀 / 攀爬中键位）。
     */
    @SubscribeEvent
    public static void onRenderClimbHudOverlay(RenderGuiOverlayEvent.Post event) {
        if (event.getOverlay() != VanillaGuiOverlay.HOTBAR.type()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.screen != null || mc.options.hideGui) {
            return;
        }
        if (!climbing && !showClimbPrompt) {
            return;
        }
        if (GiantessPointSelectController.isSelecting()) {
            return;
        }

        int screenW = event.getWindow().getGuiScaledWidth();
        int screenH = event.getWindow().getGuiScaledHeight();

        if (!climbing) {
            List<KeyHintRow> rows = List.of(new KeyHintRow(
                    SilverKeyIcons.doubleTap(SilverKeyIcons.keyCapForMapping(mc.options.keyJump)),
                    SilverKeyIcons.translatable("gtsandbox.hud.climb.start", ChatFormatting.WHITE)
            ));
            KeyHintHudCard.render(
                    event.getGuiGraphics(), screenW, screenH,
                    I18n.get("gtsandbox.hud.climb.available_title"), 0xFFFFD866, rows, false, 0.0F);
            return;
        }

        List<KeyHintRow> rows = List.of(
                new KeyHintRow(
                        SilverKeyIcons.pair(
                                SilverKeyIcons.keyCapForMapping(mc.options.keyUp),
                                SilverKeyIcons.keyCapForMapping(mc.options.keyDown)),
                        SilverKeyIcons.translatable("gtsandbox.hud.climb.vertical", ChatFormatting.WHITE)),
                new KeyHintRow(
                        SilverKeyIcons.pair(
                                SilverKeyIcons.keyCapForMapping(mc.options.keyLeft),
                                SilverKeyIcons.keyCapForMapping(mc.options.keyRight)),
                        SilverKeyIcons.translatable("gtsandbox.hud.climb.strafe", ChatFormatting.WHITE)),
                new KeyHintRow(
                        SilverKeyIcons.keyCapForMapping(mc.options.keySprint),
                        SilverKeyIcons.translatable("gtsandbox.hud.climb.boost", ChatFormatting.WHITE)),
                new KeyHintRow(
                        SilverKeyIcons.keyCapForMapping(mc.options.keyJump),
                        SilverKeyIcons.translatable("gtsandbox.hud.climb.jump_off", ChatFormatting.WHITE)),
                new KeyHintRow(
                        SilverKeyIcons.keyCapForMapping(mc.options.keyShift),
                        SilverKeyIcons.translatable("gtsandbox.hud.climb.release", ChatFormatting.WHITE))
        );
        KeyHintHudCard.render(
                event.getGuiGraphics(), screenW, screenH,
                I18n.get("gtsandbox.hud.climb.active_title"), 0xFF38D9FF, rows, false, 0.0F);
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (mc.level == null || player == null || mc.isPaused()) {
            return;
        }

        if (relatchCooldown > 0) {
            relatchCooldown--;
        }

        // 旁观、乘骑或正被巨娘抓握时，立刻退出攀爬
        if (player.isSpectator() || player.isPassenger() || isHeldByAnyGiantess(mc, player)) {
            if (climbing) {
                stopClimbing(player, 6);
            }
            resetJumpTapState(player);
            return;
        }

        boolean wasFlying = prevFlying;
        boolean nowFlying = player.getAbilities().flying;
        prevFlying = nowFlying;

        // 已在飞行中（非本 tick 双击空格刚触发的创造飞行）时直接放行并退出攀爬
        if (nowFlying && wasFlying) {
            if (climbing) {
                stopClimbing(player, 6);
            }
            resetJumpTapState(player);
            return;
        }

        if (!climbing) {
            tryStartClimbing(mc, player, wasFlying);
        } else {
            if (nowFlying) {
                stopClimbing(player, 6);
                resetJumpTapState(player);
                return;
            }
            tickActiveClimbing(mc, player);
        }
    }

    private static void resetJumpTapState(LocalPlayer player) {
        prevJumpDown = player.input.jumping;
        lastJumpTapMs = 0L;
        showClimbPrompt = false;
    }

    private static boolean isHeldByAnyGiantess(Minecraft mc, LocalPlayer player) {
        if (mc.level == null) {
            return false;
        }
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e instanceof GiantessDummyEntity g && g.isAlive()
                    && g.getGrabState() != GiantessDummyEntity.GRAB_IDLE
                    && g.getGrabbedEntity() == player) {
                return true;
            }
        }
        return false;
    }

    private record BestObbHit(
            GiantessDummyEntity giantess,
            OrientedBox box,
            OrientedBox.SurfaceContact contact
    ) {
    }

    @Nullable
    private static BestObbHit findNearestClimbableSurface(Minecraft mc, Vec3 probePoint,
                                                          @Nullable GiantessDummyEntity onlyGiantess,
                                                          double maxDist, boolean allowStandableFaces) {
        if (mc.level == null) {
            return null;
        }
        BestObbHit best = null;
        double bestScore = Double.MAX_VALUE;

        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof GiantessDummyEntity g) || !g.isAlive()) {
                continue;
            }
            if (onlyGiantess != null && g != onlyGiantess) {
                continue;
            }
            GiantessObbRig rig = g.getObbRig();
            if (!rig.isInitialized()) {
                continue;
            }
            if (!rig.getTotalBroadPhase().inflate(maxDist + 0.5D).contains(probePoint)) {
                continue;
            }
            for (OrientedBox obb : rig.getCurrentBoxes()) {
                OrientedBox.SurfaceContact c = obb.queryClosestSurface(probePoint, maxDist);
                if (c == null) {
                    continue;
                }
                // 起攀检测时忽略朝上平缓顶面（用于正常站立行走，不误触发攀爬）；
                // 活跃攀爬期间允许经过斜顶面/边棱过渡，避免到达棱边时瞬间失锁脱落抽搐！
                if (!allowStandableFaces && c.normal().y >= 0.72D) {
                    continue;
                }
                // 已经攀附在某部位上时给予轻微滞回偏好，避免在相邻 OBB 接缝处高频抖跳
                double bias = (climbedPartId != null && climbedPartId.equals(obb.partId)) ? -0.08D : 0.0D;
                // 活跃攀爬时若存在明确侧壁，明显优先于平缓顶面（如腰带/裙摆顶缘），防止刚爬到棱边就丢掉主壁面法线
                if (allowStandableFaces && c.normal().y >= 0.62D) {
                    bias += 0.28D;
                }
                if (c.distance() + bias < bestScore) {
                    bestScore = c.distance() + bias;
                    best = new BestObbHit(g, obb, c);
                }
            }
        }
        return best;
    }

    private static void tryStartClimbing(Minecraft mc, LocalPlayer player, boolean wasFlying) {
        if (mc.screen != null || relatchCooldown > 0 || player.isShiftKeyDown()
                || GiantessObbCollisionManager.isInAnyThrowGrace(player)) {
            prevJumpDown = player.input.jumping;
            lastJumpTapMs = 0L;
            showClimbPrompt = false;
            return;
        }

        boolean jumpDown = player.input.jumping;
        boolean jumpEdge = jumpDown && !prevJumpDown;
        prevJumpDown = jumpDown;

        Vec3 chestPos = player.position().add(0.0D, player.getBbHeight() * 0.54D, 0.0D);
        Vec3 lookHoriz = Vec3.directionFromRotation(0.0F, player.getYRot());
        BestObbHit hit = findNearestClimbableSurface(mc, chestPos, null, LATCH_DETECT_DIST, false);
        if (hit == null) {
            // 视线前方微探，兼容贴近凸出腰带/裙摆或跳跃瞬间的起攀提示
            hit = findNearestClimbableSurface(
                    mc, chestPos.add(lookHoriz.scale(0.32D)), null, LATCH_DETECT_DIST, false);
        }
        Vec3 intoWall = null;
        boolean facingSurface = false;
        if (hit != null) {
            Vec3 n = hit.contact().normal();
            Vec3 horizInto = new Vec3(-n.x, 0.0D, -n.z);
            double horizLen = horizInto.length();
            if (horizLen >= 1.0E-4D) {
                intoWall = horizInto.scale(1.0D / horizLen);
                double facingDot = lookHoriz.x * intoWall.x + lookHoriz.z * intoWall.z;
                facingSurface = facingDot > LATCH_FACING_DOT;
            }
        }

        // 贴近且面向可攀爬表面时显示右下角 GUI 提示卡片（只要提示出现，双击空格就能触发）
        showClimbPrompt = hit != null && facingSurface && !wasFlying && !player.getAbilities().flying;

        if (!jumpEdge) {
            return;
        }

        long now = System.currentTimeMillis();
        boolean isDoubleSpace = (now - lastJumpTapMs) <= DOUBLE_SPACE_WINDOW_MS;
        if (!isDoubleSpace) {
            lastJumpTapMs = now;
            return;
        }

        // 双击空格：若此刻未贴近且未面向表面，则仅更新时间戳，不误触发
        if (hit == null || !facingSurface || intoWall == null) {
            lastJumpTapMs = now;
            return;
        }

        // 创造模式下第 2 下空格可能刚切进飞行，这里顺手取消飞行并改为抓附攀爬
        if (player.getAbilities().flying && !wasFlying) {
            player.getAbilities().flying = false;
            player.onUpdateAbilities();
            prevFlying = false;
        }

        lastJumpTapMs = 0L;
        showClimbPrompt = false;
        climbing = true;
        climbedGiantessId = hit.giantess().getId();
        climbedPartId = hit.box().partId;
        lostSurfaceTicks = 0;
        climbPhase = 0.0F;
        lastSoundPhase = 0.0F;
        smoothedNormal = hit.contact().normal().normalize();
        climbSurfaceYaw = (float) (Mth.atan2(intoWall.z, intoWall.x) * Mth.RAD_TO_DEG) - 90.0F;
        climbSurfacePitch = computeSurfacePitchDeg(smoothedNormal);
        climbMoveIntensity = 0.0F;
        climbLateralRatio = 0.0F;
        syncTickCounter = 0;

        player.setDeltaMovement(Vec3.ZERO);
        player.fallDistance = 0.0F;
        boolean hitSoftCloth = GiantessModelCatalog.isSoftClothStyle(hit.giantess().getModelPreset());
        GiantessSoundResolver.playForPlayer(
                player,
                hit.giantess().getModelPreset(),
                hitSoftCloth ? GiantessSoundSlot.CLIMB_PLAYER_CLOTH : GiantessSoundSlot.CLIMB_PLAYER_LADDER,
                hitSoftCloth ? SoundEvents.WOOL_STEP : SoundEvents.LADDER_STEP,
                0.55F, 1.05F);
        prevShiftDown = player.isShiftKeyDown();
        prevJumpDown = player.input.jumping;

        syncClimbState(player, true);
    }

    private static void tickActiveClimbing(Minecraft mc, LocalPlayer player) {
        if (mc.level == null) {
            stopClimbing(player, 4);
            return;
        }
        Entity ent = mc.level.getEntity(climbedGiantessId);
        if (!(ent instanceof GiantessDummyEntity giantess) || !giantess.isAlive()) {
            stopClimbing(player, 4);
            return;
        }
        GiantessObbRig rig = giantess.getObbRig();
        if (!rig.isInitialized()) {
            stopClimbing(player, 4);
            return;
        }

        // 1. 先执行精确 3D 局部空间刚体随动携带（巨娘走路/转身/抬腿时玩家牢牢贴在身上绝不抖落！）
        if (climbedPartId != null) {
            OrientedBox prevObb = rig.findPrevBox(climbedPartId);
            OrientedBox currObb = rig.findCurrBox(climbedPartId);
            if (prevObb != null && currObb != null) {
                Vec3 oldPos = player.position();
                Vec3 localPos = prevObb.worldToLocal(oldPos);
                Vec3 carriedPos = currObb.localToWorld(localPos);
                Vec3 carryDelta = carriedPos.subtract(oldPos);
                double maxStepSq = Math.max(25.0D, Math.pow(giantess.getGiantessScale() * 0.85D, 2.0D));
                if (carryDelta.lengthSqr() > 1.0E-9D && carryDelta.lengthSqr() <= maxStepSq) {
                    player.setPos(oldPos.x + carryDelta.x, oldPos.y + carryDelta.y, oldPos.z + carryDelta.z);
                }
            }
        }

        // 2. 重新查询最近的可攀爬 OBB 表面（允许经过斜顶面/边棱/挑檐底面平滑过渡，杜绝抵达棱边或裙摆/腰带突起时失锁脱落！）
        Vec3 chestPos = player.position().add(0.0D, player.getBbHeight() * 0.54D, 0.0D);
        Vec3 prevIntoWall = Vec3.directionFromRotation(0.0F, climbSurfaceYaw);
        BestObbHit hit = findNearestClimbableSurface(mc, chestPos, giantess, KEEP_CLIMB_DIST, true);
        if (hit == null) {
            // 绕过外凸裙摆/腰带/衣袖尖缘的一瞬间，胸部可能短暂悬离薄片：多向兜底探测相邻壁面继续吸附，绝不直接掉落！
            hit = findNearestClimbableSurface(mc,
                    chestPos.add(prevIntoWall.x * 0.65D, 0.62D, prevIntoWall.z * 0.65D),
                    giantess, FALLBACK_CLIMB_DIST, true);
            if (hit == null) {
                hit = findNearestClimbableSurface(mc,
                        chestPos.add(0.0D, 0.78D, 0.0D),
                        giantess, FALLBACK_CLIMB_DIST, true);
            }
            if (hit == null) {
                hit = findNearestClimbableSurface(mc,
                        chestPos.add(prevIntoWall.x * 0.85D, -0.35D, prevIntoWall.z * 0.85D),
                        giantess, FALLBACK_CLIMB_DIST, true);
            }
        }
        if (hit == null) {
            if (tryAutoMantleTop(mc, player, giantess, prevIntoWall)) {
                return;
            }
            lostSurfaceTicks++;
            if (lostSurfaceTicks <= MAX_LOST_SURFACE_TICKS) {
                // 宽限数帧等待动作/接缝恢复，防止转身或跨越 OBB 缝隙的一瞬间被立刻甩落
                player.setDeltaMovement(Vec3.ZERO);
                player.fallDistance = 0.0F;
                syncClimbState(player, true);
                return;
            }
            stopClimbing(player, 4);
            return;
        }
        lostSurfaceTicks = 0;

        // 将邻近多块 OBB 表面法线做距离加权混合与帧间球面平滑，使绕腿/翻腰/爬胸时顺着曲面弧度连续过渡
        Vec3 blendedNormal = sampleBlendedSurfaceNormal(chestPos, giantess, hit);
        Vec3 nextNormal = smoothedNormal.lerp(blendedNormal, 0.38D);
        if (nextNormal.lengthSqr() > 1.0E-5D) {
            smoothedNormal = nextNormal.normalize();
        } else {
            smoothedNormal = blendedNormal;
        }
        Vec3 wallNormal = smoothedNormal;
        Vec3 horizNormal = new Vec3(wallNormal.x, 0.0D, wallNormal.z);
        Vec3 intoWall;
        if (horizNormal.lengthSqr() < 0.04D) {
            // 已爬至近似水平顶面正上方或挑檐底面正下方：沿用上一次进墙方向，防止法线水平分量归零引发方向乱甩
            intoWall = prevIntoWall;
            horizNormal = intoWall.scale(-1.0D);
        } else {
            horizNormal = horizNormal.normalize();
            intoWall = horizNormal.scale(-1.0D);
            float targetYaw = (float) (Mth.atan2(intoWall.z, intoWall.x) * Mth.RAD_TO_DEG) - 90.0F;
            climbSurfaceYaw = approachAngleDeg(climbSurfaceYaw, targetYaw, 26.0F);
        }
        float targetPitch = computeSurfacePitchDeg(wallNormal);
        climbSurfacePitch = Mth.lerp(0.32F, climbSurfacePitch, targetPitch);

        // 3. 解析玩家攀爬输入（松开方向键自动稳稳停驻；打开 GUI / 聊天框时暂停响应）
        boolean screenOpen = mc.screen != null;
        float fwd = screenOpen ? 0.0F : player.input.forwardImpulse;
        float left = screenOpen ? 0.0F : player.input.leftImpulse;
        boolean rawJump = player.input.jumping;
        boolean jumpEdge = !screenOpen && rawJump && !prevJumpDown;
        prevJumpDown = rawJump;
        boolean rawSneak = player.isShiftKeyDown();
        boolean shiftEdge = !screenOpen && rawSneak && !prevShiftDown;
        prevShiftDown = rawSneak;
        boolean boost = !screenOpen && mc.options.keySprint.isDown();

        // 单按 Shift：立即松手脱离（与掌心挣脱键位统一，零双击误触）
        if (shiftEdge) {
            stopClimbing(player, 14);
            player.playSound(SoundEvents.WOOL_STEP, 0.4F, 0.85F);
            return;
        }

        // 单按空格：爽快蹬身跳离（配 S 向后大跳，中性或配 W 偏向上跳越棱）
        if (jumpEdge) {
            boolean kickBack = fwd < -0.15F;
            double outPower = kickBack ? 0.52D : 0.36D;
            double upPower = kickBack ? 0.46D : 0.54D;
            Vec3 kickVel = new Vec3(horizNormal.x * outPower, upPower, horizNormal.z * outPower);
            stopClimbing(player, 12);
            player.setDeltaMovement(kickVel);
            player.playSound(SoundEvents.PLAYER_ATTACK_NODAMAGE, 0.45F, 1.25F);
            return;
        }

        // 垂直攀爬意图（W 上爬；低头俯视 > 52° 按 W 顺势下爬；S 下爬；松开键自动停驻）
        double speed = boost ? 0.27D : 0.175D;
        double verticalMove = 0.0D;
        if (fwd > 0.05F) {
            verticalMove = (player.getXRot() > 52.0F ? -speed : speed) * fwd;
        } else if (fwd < -0.05F) {
            verticalMove = speed * fwd; // fwd < 0 -> 下爬
        }

        // 绕身横移向量（相对面朝墙面的右方/左方）
        Vec3 wallRight = new Vec3(-intoWall.z, 0.0D, intoWall.x).normalize();
        double lateralMove = -left * speed * 0.85D; // left > 0 为按 A（向左）

        // 4. 抵达棱边/斜顶面/挑檐突起（外凸裙摆、宽袖底沿）处理：
        boolean nearTopEdge = wallNormal.y >= 0.42D;
        boolean underOverhang = wallNormal.y <= -0.32D;
        if ((verticalMove > 0.02D || (wallNormal.y >= 0.64D && verticalMove >= -0.01D))
                && tryAutoMantleTop(mc, player, giantess, intoWall)) {
            return;
        }

        // 4a. 检测头顶上方是否存在外凸挑檐（例如爬大腿时上方遇到外扩裙摆下沿）：
        //     先探测外上方是否已可抓住裙摆外侧壁直接绕上去；否则标记 underOverhang 顺沿向外绕出！
        if (verticalMove > 0.02D && !nearTopEdge) {
            BestObbHit overhead = findOverheadOverhang(chestPos, giantess, hit.box().partId);
            if (underOverhang || overhead != null) {
                BestObbHit outerWall = findOuterOverhangWall(chestPos, giantess, horizNormal,
                        overhead != null ? overhead.box().partId : hit.box().partId);
                if (outerWall != null) {
                    hit = outerWall;
                    wallNormal = hit.contact().normal();
                    Vec3 oHoriz = new Vec3(wallNormal.x, 0.0D, wallNormal.z);
                    if (oHoriz.lengthSqr() > 0.04D) {
                        horizNormal = oHoriz.normalize();
                        intoWall = horizNormal.scale(-1.0D);
                        wallRight = new Vec3(-intoWall.z, 0.0D, intoWall.x).normalize();
                        climbSurfaceYaw = (float) (Mth.atan2(intoWall.z, intoWall.x) * Mth.RAD_TO_DEG) - 90.0F;
                    }
                    underOverhang = false;
                } else if (overhead != null) {
                    // 头顶刚碰到裙摆下沿且外缘还没探出：自动切到挑檐底面平滑向外绕爬，绝不顶死在裙底掉下来！
                    hit = overhead;
                    wallNormal = hit.contact().normal();
                    underOverhang = true;
                }
            }
        }

        if (verticalMove > 0.02D && nearTopEdge) {
            // 前上方探针：检测内缩的高一级身体壁面（例如从鞋面无缝接力爬上小腿/大腿/躯干）
            Vec3 upperProbe = chestPos.add(intoWall.x * 0.72D, 0.42D, intoWall.z * 0.72D);
            BestObbHit upperWall = findNearestClimbableSurface(mc, upperProbe, giantess, 0.88D, false);
            if (upperWall != null && !upperWall.box().partId.equals(hit.box().partId)) {
                hit = upperWall;
                wallNormal = hit.contact().normal();
                Vec3 uHoriz = new Vec3(wallNormal.x, 0.0D, wallNormal.z);
                if (uHoriz.lengthSqr() > 0.04D) {
                    horizNormal = uHoriz.normalize();
                    intoWall = horizNormal.scale(-1.0D);
                    wallRight = new Vec3(-intoWall.z, 0.0D, intoWall.x).normalize();
                    climbSurfaceYaw = (float) (Mth.atan2(intoWall.z, intoWall.x) * Mth.RAD_TO_DEG) - 90.0F;
                }
                nearTopEdge = false;
            }
        }
        climbedPartId = hit.box().partId;

        // 5. 下爬触碰实心地面时顺滑落地脱离攀爬
        if (verticalMove < -0.02D && !mc.level.noCollision(player, player.getBoundingBox().move(0.0D, -0.18D, 0.0D))) {
            stopClimbing(player, 8);
            return;
        }

        // 6. 沿墙面切向平移 + 柔和贴面约束（同时兼容顶沿越棱与挑檐向外绕爬！）
        Vec3 tangentUp = new Vec3(0.0D, 1.0D, 0.0D)
                .subtract(wallNormal.scale(wallNormal.y));
        if (tangentUp.lengthSqr() > 1.0E-4D) {
            tangentUp = tangentUp.normalize();
        } else {
            // 法线几乎纯竖直：顶面时按 W 向内越棱(intoWall)，挑檐底面时按 W 必须向外绕出(horizNormal)！
            tangentUp = (wallNormal.y < 0.0D) ? horizNormal : intoWall;
        }

        Vec3 desiredStep;
        if (verticalMove > 0.02D && nearTopEdge) {
            // 已经抵达顶部棱角但尚未触发翻越：顺着“向上+向内越棱”的方向平稳推进，绝不原地回弹抽搐
            desiredStep = intoWall.scale(verticalMove * 0.85D)
                    .add(0.0D, verticalMove * 0.65D, 0.0D)
                    .add(wallRight.scale(lateralMove));
        } else if (verticalMove > 0.02D && underOverhang) {
            // 处于外凸裙摆/挑檐下方按 W 上爬：平滑沿挑檐外侧方向绕出并微抬高度准备接力上裙面
            Vec3 outDir = horizNormal.lengthSqr() > 1.0E-4D ? horizNormal : prevIntoWall.scale(-1.0D);
            double upAssist = wallNormal.y > -0.75D ? verticalMove * 0.45D : verticalMove * 0.12D;
            desiredStep = outDir.scale(verticalMove * 0.95D)
                    .add(0.0D, upAssist, 0.0D)
                    .add(wallRight.scale(lateralMove));
        } else {
            desiredStep = tangentUp.scale(verticalMove).add(wallRight.scale(lateralMove));
        }

        Vec3 targetChest = hit.contact().surfacePoint().add(wallNormal.scale(SURFACE_STANDOFF)).add(desiredStep);
        if (verticalMove > 0.02D && nearTopEdge) {
            // 防止 surfacePoint 被卡死在棱边顶缘时把刚抬起的身体拉回下方
            targetChest = new Vec3(targetChest.x, Math.max(targetChest.y, chestPos.y + verticalMove * 0.55D), targetChest.z);
        } else if (verticalMove > 0.02D && underOverhang) {
            // 绕挑檐底面外爬时不要被朝下的 SURFACE_STANDOFF 越压越低导致脱手掉落
            targetChest = new Vec3(targetChest.x, Math.max(targetChest.y, chestPos.y - 0.06D), targetChest.z);
        }
        Vec3 desiredPos = targetChest.subtract(0.0D, player.getBbHeight() * 0.54D, 0.0D);

        // 柔和插值贴面，消除绕腿/腰部转角时的跳变
        Vec3 smoothPos = player.position().lerp(desiredPos, 0.68D);
        Vec3 actualDelta = smoothPos.subtract(player.position());

        // 若前方存在真实世界方块阻挡（例如巨娘靠墙/腿踩草地），不强行穿进实心方块
        AABB nextBox = player.getBoundingBox().move(actualDelta);
        if (mc.level.noCollision(player, nextBox)) {
            player.setPos(smoothPos.x, smoothPos.y, smoothPos.z);
        } else {
            // 仅尝试垂直分量避免卡墙
            AABB vertBox = player.getBoundingBox().move(0.0D, actualDelta.y, 0.0D);
            if (mc.level.noCollision(player, vertBox)) {
                player.setPos(player.getX(), player.getY() + actualDelta.y, player.getZ());
            }
        }

        player.setDeltaMovement(Vec3.ZERO);
        player.fallDistance = 0.0F;
        player.setOnGround(false);

        // 7. 推进攀爬动画相位、平滑运动强度与横移占比，并柔和对齐玩家躯干朝向（不锁定相机视角）
        double movedDist = Math.hypot(verticalMove, lateralMove);
        float targetIntensity = (float) Mth.clamp(movedDist / 0.175D, 0.0D, 1.0D);
        climbMoveIntensity = Mth.lerp(targetIntensity > climbMoveIntensity ? 0.42F : 0.24F,
                climbMoveIntensity, targetIntensity);
        if (movedDist > 0.01D) {
            float targetLat = (float) Mth.clamp(lateralMove / movedDist, -1.0D, 1.0D);
            climbLateralRatio = Mth.lerp(0.35F, climbLateralRatio, targetLat);
            // 下爬时相位小幅反转，动作更贴合重力发力方向
            double phaseDir = (verticalMove < -0.02D && Math.abs(lateralMove) < Math.abs(verticalMove)) ? -0.85D : 1.0D;
            climbPhase += (float) (movedDist * 3.6D * phaseDir);
            if (Math.abs(climbPhase - lastSoundPhase) >= Mth.PI) {
                lastSoundPhase = climbPhase;
                boolean softCloth = GiantessModelCatalog.isSoftClothStyle(giantess.getModelPreset());
                GiantessSoundResolver.playForPlayer(
                        player,
                        giantess.getModelPreset(),
                        softCloth ? GiantessSoundSlot.CLIMB_PLAYER_CLOTH : GiantessSoundSlot.CLIMB_PLAYER_LADDER,
                        softCloth ? SoundEvents.WOOL_STEP : SoundEvents.LADDER_STEP,
                        0.42F, 0.92F + player.getRandom().nextFloat() * 0.18F);
            }
        } else {
            climbLateralRatio = Mth.lerp(0.22F, climbLateralRatio, 0.0F);
        }

        // 仅平滑对齐躯干朝向（yBodyRot）面向壁面，保持玩家头部/相机视角完全自由环顾
        player.yBodyRot = approachAngleDeg(player.yBodyRot, climbSurfaceYaw, 28.0F);

        BodyClimbStateRegistry.setClientState(
                player.getUUID(), true, climbPhase, climbSurfaceYaw,
                climbSurfacePitch, climbMoveIntensity, climbLateralRatio);
        syncTickCounter++;
        if (syncTickCounter >= 3) {
            syncTickCounter = 0;
            syncClimbState(player, true);
        }
    }

    /**
     * 多距离、坡面友好型顶部翻越检测：
     * <ul>
     *   <li>沿入墙方向（及玩家视线水平方向）分段探测 0.45~1.15 格，同时兼容窄鞋面、斜小腿/大腿、宽肩台与头顶；</li>
     *   <li>采样落点中心与上坡缘取最高支撑面，避免在 35°~50° 斜面上翻越后被 SAT 立刻推下边缘；</li>
     *   <li>校验玩家实际站立净空与世界方块防穿模，并在翻越成功时给温和向前落稳初速。</li>
     * </ul>
     */
    private static boolean tryAutoMantleTop(Minecraft mc, LocalPlayer player,
                                            GiantessDummyEntity giantess, Vec3 intoWall) {
        if (mc.level == null) {
            return false;
        }
        GiantessObbRig rig = giantess.getObbRig();
        List<OrientedBox> boxes = rig.getCurrentBoxes();
        double minY = player.getY() - 0.25D;
        double maxY = player.getY() + 1.72D;

        Vec3 lookHoriz = Vec3.directionFromRotation(0.0F, player.getYRot());
        Vec3[] probeDirs = (lookHoriz.dot(intoWall) > 0.25D && lookHoriz.distanceToSqr(intoWall) > 0.05D)
                ? new Vec3[]{intoWall, lookHoriz}
                : new Vec3[]{intoWall};
        double[] probeDists = {0.48D, 0.72D, 0.98D, 1.22D};

        double bestX = 0.0D;
        double bestY = Double.NaN;
        double bestZ = 0.0D;
        Vec3 bestDir = intoWall;

        for (Vec3 dir : probeDirs) {
            for (double dist : probeDists) {
                double candX = player.getX() + dir.x * dist;
                double candZ = player.getZ() + dir.z * dist;

                double topCenter = queryHighestTopSurface(boxes, candX, candZ, minY, maxY);
                if (Double.isNaN(topCenter)) {
                    continue;
                }
                // 在斜面上同步探测上坡侧 0.24 格处高度，确保 0.6 宽的玩家脚底整块稳稳落于斜面上方不被 SAT 弹回
                double topUphill = queryHighestTopSurface(
                        boxes, candX + dir.x * 0.24D, candZ + dir.z * 0.24D, minY, maxY + 0.35D);
                double landY = (!Double.isNaN(topUphill) && topUphill > topCenter && (topUphill - topCenter) <= 0.42D)
                        ? topUphill
                        : topCenter;

                // 校验站立净空（跳过顶面不超过落脚点 +0.28 的同层接缝盒，防止鞋/踝/肩缝误判阻挡）
                if (!hasMantleHeadroom(mc, player, boxes, candX, landY, candZ)) {
                    continue;
                }
                // 避免在腰带/裙摆/胸口等中途凸缘误判“登顶”而中断攀爬（头部不阻断，确保肩台仍可正常翻上）
                if (hasContinuationWallAbove(boxes, candX, landY, candZ, dir)) {
                    continue;
                }

                bestX = candX;
                bestY = landY;
                bestZ = candZ;
                bestDir = dir;
                break;
            }
            if (!Double.isNaN(bestY)) {
                break;
            }
        }

        if (Double.isNaN(bestY)) {
            return false;
        }

        // 优雅翻越站上顶面（同步把合法落点发往服务端 resetPosition，彻底杜绝服务端 moved wrongly 拉回地面！）
        double landY = bestY + 0.12D;
        stopClimbingAndSyncMantle(player, 12, bestX, landY, bestZ);
        player.setPos(bestX, landY, bestZ);
        player.setDeltaMovement(bestDir.x * 0.14D, 0.06D, bestDir.z * 0.14D);
        player.setOnGround(true);
        player.fallDistance = 0.0F;
        player.playSound(SoundEvents.WOOL_STEP, 0.5F, 1.15F);
        return true;
    }

    private static double queryHighestTopSurface(List<OrientedBox> boxes, double wx, double wz,
                                                 double minY, double maxY) {
        double bestTop = Double.NaN;
        for (OrientedBox obb : boxes) {
            double topY = obb.queryTopSurfaceY(wx, wz, minY, maxY, 0.18D);
            if (!Double.isNaN(topY) && topY >= minY && topY <= maxY) {
                // 确认该处确实是可站立朝上面而非悬空底面/极窄竖片
                OrientedBox.SurfaceContact check = obb.queryClosestSurface(new Vec3(wx, topY + 0.16D, wz), 0.35D);
                if (check != null && check.normal().y >= 0.48D) {
                    if (Double.isNaN(bestTop) || topY > bestTop) {
                        bestTop = topY;
                    }
                }
            }
        }
        return bestTop;
    }

    /**
     * 判断落脚平台正上方内侧是否仍有持续上升的躯干/裙摆壁面（如腰带上方仍是束腰），
     * 避免中途误判为顶面而强行退出攀爬；排除 HEAD 区域以免影响正常翻上肩台。
     */
    private static boolean hasContinuationWallAbove(List<OrientedBox> boxes,
                                                    double x, double landY, double z, Vec3 dir) {
        double[] fwdOffsets = {0.16D, 0.44D};
        double[] yOffsets = {0.65D, 1.35D};
        for (double fd : fwdOffsets) {
            for (double yd : yOffsets) {
                Vec3 probe = new Vec3(x + dir.x * fd, landY + yd, z + dir.z * fd);
                for (OrientedBox obb : boxes) {
                    if (obb.region == OrientedBox.BodyRegion.HEAD) {
                        continue;
                    }
                    OrientedBox.SurfaceContact c = obb.queryClosestSurface(probe, 0.22D);
                    if (c != null && c.normal().y < 0.55D && c.normal().y > -0.45D) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean hasMantleHeadroom(Minecraft mc, LocalPlayer player, List<OrientedBox> boxes,
                                             double x, double landY, double z) {
        Vec3 waist = new Vec3(x, landY + 0.62D, z);
        Vec3 head = new Vec3(x, landY + 1.42D, z);
        for (OrientedBox other : boxes) {
            if (other.broadPhase.maxY <= landY + 0.28D) {
                continue;
            }
            if (other.distanceToSqr(waist) < 0.032D || other.distanceToSqr(head) < 0.032D) {
                return false;
            }
        }
        AABB targetAabb = player.getBoundingBox().move(
                x - player.getX(),
                (landY + 0.12D) - player.getY(),
                z - player.getZ()
        );
        return mc.level != null && mc.level.noCollision(player, targetAabb);
    }

    /**
     * 探测头顶正上方是否存在外凸挑檐（例如爬大腿/腰侧时顶上探出的裙摆下沿、宽袖底沿或下巴）。
     */
    @Nullable
    private static BestObbHit findOverheadOverhang(Vec3 chestPos,
                                                   GiantessDummyEntity giantess, String currentPartId) {
        GiantessObbRig rig = giantess.getObbRig();
        if (!rig.isInitialized()) {
            return null;
        }
        Vec3 headProbe = chestPos.add(0.0D, 0.72D, 0.0D);
        BestObbHit best = null;
        double bestDist = Double.MAX_VALUE;
        for (OrientedBox obb : rig.getCurrentBoxes()) {
            if (obb.partId.equals(currentPartId)) {
                continue;
            }
            OrientedBox.SurfaceContact c = obb.queryClosestSurface(headProbe, 0.52D);
            if (c != null && c.normal().y <= -0.32D && c.distance() < bestDist) {
                bestDist = c.distance();
                best = new BestObbHit(giantess, obb, c);
            }
        }
        return best;
    }

    /**
     * 在挑檐外缘上方探测可接力攀爬的外侧斜壁/竖壁（例如从裙摆下沿顺滑绕上裙子外表面）。
     */
    @Nullable
    private static BestObbHit findOuterOverhangWall(Vec3 chestPos, GiantessDummyEntity giantess,
                                                    Vec3 outwardDir, String overhangPartId) {
        GiantessObbRig rig = giantess.getObbRig();
        if (!rig.isInitialized()) {
            return null;
        }
        double[] outDists = {0.42D, 0.80D};
        BestObbHit best = null;
        double bestScore = Double.MAX_VALUE;
        for (double od : outDists) {
            Vec3 probe = chestPos.add(outwardDir.x * od, 0.62D, outwardDir.z * od);
            for (OrientedBox obb : rig.getCurrentBoxes()) {
                OrientedBox.SurfaceContact c = obb.queryClosestSurface(probe, 0.75D);
                if (c == null) {
                    continue;
                }
                // 外侧壁面不能是朝下的天花板（normal.y > -0.28），且水平法线大致朝外（同向于 outwardDir）
                if (c.normal().y <= -0.28D || c.normal().y >= 0.72D) {
                    continue;
                }
                double outDot = c.normal().x * outwardDir.x + c.normal().z * outwardDir.z;
                if (outDot < 0.25D) {
                    continue;
                }
                double bias = obb.partId.equals(overhangPartId) ? -0.08D : 0.0D;
                if (c.distance() + bias < bestScore) {
                    bestScore = c.distance() + bias;
                    best = new BestObbHit(giantess, obb, c);
                }
            }
            if (best != null) {
                break;
            }
        }
        return best;
    }

    /**
     * 对玩家胸口附近的临近 OBB 表面法线执行反距离加权混合，形成连续曲面法线，
     * 消除多块 OBB 接缝与腿/腰棱角处的法线突变。
     */
    private static Vec3 sampleBlendedSurfaceNormal(Vec3 chestPos, GiantessDummyEntity giantess, BestObbHit primaryHit) {
        Vec3 primaryNormal = primaryHit.contact().normal();
        GiantessObbRig rig = giantess.getObbRig();
        if (!rig.isInitialized()) {
            return primaryNormal;
        }
        double baseDist = primaryHit.contact().distance();
        double blendRadius = baseDist + 0.48D;
        double sumX = primaryNormal.x * 2.2D;
        double sumY = primaryNormal.y * 2.2D;
        double sumZ = primaryNormal.z * 2.2D;

        for (OrientedBox obb : rig.getCurrentBoxes()) {
            if (obb.partId.equals(primaryHit.box().partId)) {
                continue;
            }
            OrientedBox.SurfaceContact c = obb.queryClosestSurface(chestPos, blendRadius);
            if (c == null) {
                continue;
            }
            // 排除与主法线反向的背面/天花板，避免在薄片双面间互相抵消
            if (c.normal().dot(primaryNormal) < 0.15D) {
                continue;
            }
            double deltaDist = Math.max(0.0D, c.distance() - baseDist);
            double weight = 1.0D / Math.pow(0.18D + deltaDist * 2.2D, 2.0D);
            sumX += c.normal().x * weight;
            sumY += c.normal().y * weight;
            sumZ += c.normal().z * weight;
        }

        Vec3 blended = new Vec3(sumX, sumY, sumZ);
        return blended.lengthSqr() > 1.0E-5D ? blended.normalize() : primaryNormal;
    }

    /**
     * 将表面外法线转换为贴面坡度角（度）：0° 为垂直墙，正值为前倾斜面，负值为倒挂挑檐。
     */
    private static float computeSurfacePitchDeg(Vec3 normal) {
        double horizLen = Math.hypot(normal.x, normal.z);
        float pitchDeg = (float) (Mth.atan2(normal.y, Math.max(0.08D, horizLen)) * Mth.RAD_TO_DEG);
        return Mth.clamp(pitchDeg, -38.0F, 62.0F);
    }

    /**
     * 角度安全平滑插值（自动处理 ±180° 跨越，单步限幅避免急甩）。
     */
    private static float approachAngleDeg(float current, float target, float maxStepDeg) {
        float delta = Mth.wrapDegrees(target - current);
        return current + Mth.clamp(delta, -maxStepDeg, maxStepDeg);
    }

    private static void stopClimbing(LocalPlayer player, int cooldownTicks) {
        clearLocalClimbState(player, cooldownTicks);
        syncClimbState(player, false);
    }

    private static void stopClimbingAndSyncMantle(LocalPlayer player, int cooldownTicks,
                                                  double mantleX, double mantleY, double mantleZ) {
        clearLocalClimbState(player, cooldownTicks);
        BodyClimbStateRegistry.setClientState(player.getUUID(), false, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SBodyClimbStatePacket(
                false, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, true, mantleX, mantleY, mantleZ));
    }

    private static void clearLocalClimbState(LocalPlayer player, int cooldownTicks) {
        climbing = false;
        climbedGiantessId = -1;
        climbedPartId = null;
        relatchCooldown = cooldownTicks;
        lostSurfaceTicks = 0;
        climbSurfacePitch = 0.0F;
        climbMoveIntensity = 0.0F;
        climbLateralRatio = 0.0F;
        smoothedNormal = new Vec3(0.0D, 0.0D, -1.0D);
        prevShiftDown = false;
        resetJumpTapState(player);
        BodyClimbStateRegistry.setClientState(player.getUUID(), false, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
    }

    private static void syncClimbState(LocalPlayer player, boolean active) {
        BodyClimbStateRegistry.setClientState(
                player.getUUID(), active, climbPhase, climbSurfaceYaw,
                climbSurfacePitch, climbMoveIntensity, climbLateralRatio);
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SBodyClimbStatePacket(
                active, climbPhase, climbSurfaceYaw,
                climbSurfacePitch, climbMoveIntensity, climbLateralRatio));
    }
}
