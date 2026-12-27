package work.wstudio.gtsandbox.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.Gtsandbox;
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
 *   <li>操作直观：W 向上爬（低头看地时顺势向下）/ S 向下爬 / A·D 绕身横移 / Shift 抓稳停驻 /
 *       Ctrl(疾跑键) 加速攀爬 / S+空格 蹬墙跳离 / 爬至肩膀、头顶或手臂顶沿自动优雅翻越站上！</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class GiantessBodyClimbManager {

    private static final double LATCH_DETECT_DIST = 0.52D;
    private static final double KEEP_CLIMB_DIST = 0.96D;
    private static final double SURFACE_STANDOFF = 0.40D;
    private static final double LATCH_FACING_DOT = 0.40D;       // 面向表面最小点积（约 ±66°）
    private static final long DOUBLE_SPACE_WINDOW_MS = 420L;    // 双击空格开始攀爬时间窗
    private static final long DOUBLE_SHIFT_WINDOW_MS = 420L;    // 双击 Shift 主动松手时间窗
    private static final int HINT_REFRESH_TICKS = 20;           // 贴近提示刷新间隔（1 秒）

    private static boolean climbing = false;
    private static int climbedGiantessId = -1;
    @Nullable
    private static String climbedPartId = null;
    private static int relatchCooldown = 0;
    private static int syncTickCounter = 0;
    private static float climbPhase = 0.0F;
    private static float lastSoundPhase = 0.0F;
    private static float climbSurfaceYaw = 0.0F;
    private static boolean prevShiftDown = false;
    private static long lastShiftTapMs = 0L;
    private static boolean prevJumpDown = false;
    private static long lastJumpTapMs = 0L;
    private static boolean prevFlying = false;
    private static int hintCooldownTicks = 0;

    private GiantessBodyClimbManager() {
    }

    public static boolean isLocalClimbing() {
        return climbing;
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        climbing = false;
        climbedGiantessId = -1;
        climbedPartId = null;
        relatchCooldown = 0;
        prevShiftDown = false;
        lastShiftTapMs = 0L;
        prevJumpDown = false;
        lastJumpTapMs = 0L;
        prevFlying = false;
        hintCooldownTicks = 0;
        BodyClimbStateRegistry.clearClient();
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
        if (hintCooldownTicks > 0) {
            hintCooldownTicks--;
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
        hintCooldownTicks = 0;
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
                                                          double maxDist) {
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
                // 仅匹配侧面/斜壁（法线朝上平缓的顶面用于正常站立行走，不误触发攀爬）
                if (c.normal().y >= 0.62D) {
                    continue;
                }
                // 已经攀附在某部位上时给予轻微滞回偏好，避免在相邻 OBB 接缝处高频抖跳
                double bias = (climbedPartId != null && climbedPartId.equals(obb.partId)) ? -0.04D : 0.0D;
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
            hintCooldownTicks = 0;
            return;
        }

        boolean jumpDown = player.input.jumping;
        boolean jumpEdge = jumpDown && !prevJumpDown;
        prevJumpDown = jumpDown;

        Vec3 chestPos = player.position().add(0.0D, player.getBbHeight() * 0.54D, 0.0D);
        BestObbHit hit = findNearestClimbableSurface(mc, chestPos, null, LATCH_DETECT_DIST);
        Vec3 intoWall = null;
        boolean facingSurface = false;
        if (hit != null) {
            Vec3 n = hit.contact().normal();
            Vec3 horizInto = new Vec3(-n.x, 0.0D, -n.z);
            double horizLen = horizInto.length();
            if (horizLen >= 1.0E-4D) {
                intoWall = horizInto.scale(1.0D / horizLen);
                Vec3 lookHoriz = Vec3.directionFromRotation(0.0F, player.getYRot());
                double facingDot = lookHoriz.x * intoWall.x + lookHoriz.z * intoWall.z;
                facingSurface = facingDot > LATCH_FACING_DOT;
            }
        }

        // 贴近且面向可攀爬表面时给出操作提示（只要提示出现，双击空格就能触发）
        if (hit != null && facingSurface && !wasFlying && !player.getAbilities().flying) {
            if (hintCooldownTicks <= 0) {
                player.displayClientMessage(Component.literal("§e[攀爬] §f贴近时双击空格开始攀爬"), true);
                hintCooldownTicks = HINT_REFRESH_TICKS;
            }
        } else {
            hintCooldownTicks = 0;
        }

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
        hintCooldownTicks = 0;
        climbing = true;
        climbedGiantessId = hit.giantess().getId();
        climbedPartId = hit.box().partId;
        climbPhase = 0.0F;
        lastSoundPhase = 0.0F;
        climbSurfaceYaw = (float) (Mth.atan2(intoWall.z, intoWall.x) * Mth.RAD_TO_DEG) - 90.0F;
        syncTickCounter = 0;

        player.setDeltaMovement(Vec3.ZERO);
        player.fallDistance = 0.0F;
        player.playSound(GiantessModelCatalog.isSoftClothStyle(hit.giantess().getModelPreset())
                ? SoundEvents.WOOL_STEP : SoundEvents.LADDER_STEP, 0.55F, 1.05F);
        player.displayClientMessage(Component.literal(
                "§b[攀爬巨娘中] §fW/S 上下 · A/D 绕身 · Shift 停驻 · 双击Shift 松手 · S+空格 蹬离 · Ctrl 加速"), true);
        prevShiftDown = player.isShiftKeyDown();
        lastShiftTapMs = 0L;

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

        // 2. 重新查询最近的可攀爬 OBB 表面（实现小腿 -> 大腿 -> 躯干 -> 肩膀 -> 头部无缝跨件攀爬！）
        Vec3 chestPos = player.position().add(0.0D, player.getBbHeight() * 0.54D, 0.0D);
        BestObbHit hit = findNearestClimbableSurface(mc, chestPos, giantess, KEEP_CLIMB_DIST);
        if (hit == null) {
            // 检查是否已经刚好攀越到可站立顶面附近
            if (tryAutoMantleTop(player, giantess, Vec3.directionFromRotation(0.0F, climbSurfaceYaw))) {
                return;
            }
            stopClimbing(player, 4);
            return;
        }

        climbedPartId = hit.box().partId;
        Vec3 wallNormal = hit.contact().normal();
        Vec3 horizNormal = new Vec3(wallNormal.x, 0.0D, wallNormal.z);
        if (horizNormal.lengthSqr() < 1.0E-5D) {
            horizNormal = Vec3.directionFromRotation(0.0F, player.getYRot()).scale(-1.0D);
        } else {
            horizNormal = horizNormal.normalize();
        }
        Vec3 intoWall = horizNormal.scale(-1.0D);
        climbSurfaceYaw = (float) (Mth.atan2(intoWall.z, intoWall.x) * Mth.RAD_TO_DEG) - 90.0F;

        // 3. 解析玩家攀爬输入（打开 GUI / 聊天框时保持抓稳停驻，不响应移动或跳离）
        boolean screenOpen = mc.screen != null;
        float fwd = screenOpen ? 0.0F : player.input.forwardImpulse;
        float left = screenOpen ? 0.0F : player.input.leftImpulse;
        boolean jump = !screenOpen && player.input.jumping;
        boolean sneak = !screenOpen && player.isShiftKeyDown();
        boolean boost = !screenOpen && mc.options.keySprint.isDown();

        // 双击 Shift：主动松手自由脱落
        if (!screenOpen && sneak && !prevShiftDown) {
            long now = System.currentTimeMillis();
            if (now - lastShiftTapMs <= DOUBLE_SHIFT_WINDOW_MS) {
                stopClimbing(player, 14);
                player.playSound(SoundEvents.WOOL_STEP, 0.4F, 0.85F);
                player.displayClientMessage(Component.literal("§7[攀爬巨娘] 已松手脱离"), true);
                return;
            }
            lastShiftTapMs = now;
        }
        prevShiftDown = sneak;

        // S + 空格：爽快蹬身跳离！
        if (jump && fwd < -0.15F) {
            Vec3 kickVel = new Vec3(horizNormal.x * 0.44D, 0.48D, horizNormal.z * 0.44D);
            stopClimbing(player, 10);
            player.setDeltaMovement(kickVel);
            player.playSound(SoundEvents.PLAYER_ATTACK_NODAMAGE, 0.45F, 1.25F);
            return;
        }

        // 垂直攀爬意图（W 上爬；低头俯视 > 52° 按 W 顺势下爬；S 下爬；空格快爬；Shift 无方向键稳稳停驻）
        double speed = boost ? 0.27D : 0.175D;
        double verticalMove = 0.0D;
        if (fwd > 0.05F) {
            verticalMove = (player.getXRot() > 52.0F ? -speed : speed) * fwd;
        } else if (fwd < -0.05F) {
            verticalMove = speed * fwd; // fwd < 0 -> 下爬
        }
        if (jump && !sneak) {
            verticalMove = Math.max(verticalMove, boost ? 0.28D : 0.21D);
        }
        if (sneak && Math.abs(fwd) < 0.05F && Math.abs(left) < 0.05F && !jump) {
            verticalMove = 0.0D;
        }

        // 绕身横移向量（相对面朝墙面的右方/左方）
        Vec3 wallRight = new Vec3(-intoWall.z, 0.0D, intoWall.x).normalize();
        double lateralMove = -left * speed * 0.85D; // left > 0 为按 A（向左）

        // 4. 上爬抵达肩膀/头顶/手臂/坐姿大腿顶沿时自动优雅翻越站上！
        if (verticalMove > 0.02D && tryAutoMantleTop(player, giantess, intoWall)) {
            return;
        }

        // 5. 下爬触碰实心地面时顺滑落地脱离攀爬
        if (verticalMove < -0.02D && !mc.level.noCollision(player, player.getBoundingBox().move(0.0D, -0.18D, 0.0D))) {
            stopClimbing(player, 8);
            return;
        }

        // 6. 沿墙面切向平移 + 柔和贴面约束（避免绕弯脱手或嵌进模型）
        Vec3 tangentUp = new Vec3(0.0D, 1.0D, 0.0D)
                .subtract(wallNormal.scale(wallNormal.y));
        if (tangentUp.lengthSqr() > 1.0E-5D) {
            tangentUp = tangentUp.normalize();
        } else {
            tangentUp = new Vec3(0.0D, 1.0D, 0.0D);
        }

        Vec3 desiredStep = tangentUp.scale(verticalMove).add(wallRight.scale(lateralMove));
        Vec3 targetChest = hit.contact().surfacePoint().add(wallNormal.scale(SURFACE_STANDOFF)).add(desiredStep);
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

        // 7. 推进攀爬动画相位与柔和脚步/衣物摩擦音效
        double movedDist = Math.hypot(verticalMove, lateralMove);
        if (movedDist > 0.01D) {
            climbPhase += (float) (movedDist * 3.8D);
            if (climbPhase - lastSoundPhase >= Mth.PI) {
                lastSoundPhase = climbPhase;
                boolean softCloth = GiantessModelCatalog.isSoftClothStyle(giantess.getModelPreset());
                player.playSound(softCloth ? SoundEvents.WOOL_STEP : SoundEvents.LADDER_STEP,
                        0.42F, 0.92F + player.getRandom().nextFloat() * 0.18F);
            }
        }

        BodyClimbStateRegistry.setClientState(player.getUUID(), true, climbPhase, climbSurfaceYaw);
        syncTickCounter++;
        if (syncTickCounter >= 4) {
            syncTickCounter = 0;
            syncClimbState(player, true);
        }
    }

    /**
     * 检测上方是否抵达开阔可站立顶沿（如肩台、头顶、平举手臂或坐姿大腿），若上方净空则丝滑翻越站上去！
     */
    private static boolean tryAutoMantleTop(LocalPlayer player, GiantessDummyEntity giantess, Vec3 intoWall) {
        GiantessObbRig rig = giantess.getObbRig();
        List<OrientedBox> boxes = rig.getCurrentBoxes();
        double inwardX = player.getX() + intoWall.x * 0.68D;
        double inwardZ = player.getZ() + intoWall.z * 0.68D;
        double minY = player.getY() + 0.15D;
        double maxY = player.getY() + 1.55D;

        double bestTopY = Double.NaN;
        for (OrientedBox obb : boxes) {
            double topY = obb.queryTopSurfaceY(inwardX, inwardZ, minY, maxY, 0.25D);
            if (!Double.isNaN(topY) && topY >= minY && topY <= maxY) {
                // 校验该顶面上方是否有足够站人净空（防止在腿/躯干内部接缝处误翻越！）
                Vec3 headroomA = new Vec3(inwardX, topY + 0.55D, inwardZ);
                Vec3 headroomB = new Vec3(inwardX, topY + 1.45D, inwardZ);
                boolean blockedAbove = false;
                for (OrientedBox other : boxes) {
                    if (other.distanceToSqr(headroomA) < 0.04D || other.distanceToSqr(headroomB) < 0.04D) {
                        blockedAbove = true;
                        break;
                    }
                }
                if (!blockedAbove && (Double.isNaN(bestTopY) || topY > bestTopY)) {
                    bestTopY = topY;
                }
            }
        }

        if (Double.isNaN(bestTopY)) {
            return false;
        }

        // 优雅翻越站上顶面！
        stopClimbing(player, 8);
        player.setPos(inwardX, bestTopY + 0.08D, inwardZ);
        player.setDeltaMovement(intoWall.x * 0.08D, 0.0D, intoWall.z * 0.08D);
        player.setOnGround(true);
        player.fallDistance = 0.0F;
        player.playSound(SoundEvents.WOOL_STEP, 0.5F, 1.15F);
        return true;
    }

    private static void stopClimbing(LocalPlayer player, int cooldownTicks) {
        climbing = false;
        climbedGiantessId = -1;
        climbedPartId = null;
        relatchCooldown = cooldownTicks;
        prevShiftDown = false;
        lastShiftTapMs = 0L;
        resetJumpTapState(player);
        BodyClimbStateRegistry.setClientState(player.getUUID(), false, 0.0F, 0.0F);
        syncClimbState(player, false);
    }

    private static void syncClimbState(LocalPlayer player, boolean active) {
        BodyClimbStateRegistry.setClientState(player.getUUID(), active, climbPhase, climbSurfaceYaw);
        ModNetwork.CHANNEL.sendToServer(new ModNetwork.C2SBodyClimbStatePacket(active, climbPhase, climbSurfaceYaw));
    }
}
