package work.wstudio.gtsandboxshalin.behavior;

import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.api.GtsandboxAddonEvents;
import work.wstudio.gtsandbox.api.dialogue.GiantessDialogueDispatcher;
import work.wstudio.gtsandbox.api.dialogue.GiantessDialogueTrigger;
import work.wstudio.gtsandbox.api.sound.GiantessSoundResolver;
import work.wstudio.gtsandbox.api.sound.GiantessSoundSlot;
import work.wstudio.gtsandbox.entity.GiantessActionPlayer;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessVisionSystem;
import work.wstudio.gtsandbox.network.AcousticSoundPackets;
import work.wstudio.gtsandboxshalin.pose.ShalinActionClips;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 沙林自主性格反应与互动控制器（纯服务端权威，零客户端依赖）：
 * <ul>
 *   <li><b>健康态投喂甜食</b>：玩家手持蛋糕/曲奇/甜浆果/蜂蜜瓶/南瓜派/苹果/牛奶等右键沙林，
 *       沙林会开心接下、冒爱心粒子、触发 {@link ShalinActionClips#CLIP_SNACK_DELIGHT} 并用欢快语音致谢；</li>
 *   <li><b>蹲起打招呼</b>：玩家在沙林身前连续下蹲两次，沙林会挥手回应 {@link ShalinActionClips#CLIP_HAPPY_GREET}；</li>
 *   <li><b>甜食诱惑歪头</b>：玩家拿着甜点靠近并望向她时，沙林会俯身歪头好奇端详 {@link ShalinActionClips#CLIP_CURIOUS_PEEK}；</li>
 *   <li><b>重逢挥手 / 失联张望 / 脚下急停</b>：响应 {@link GiantessVisionSystem.VisionEvent} 自动衔接对应短反应动作；</li>
 *   <li><b>安全让权</b>：绝不打断倒地休眠、睡眠闭眼、抓取、定向踩踏、Pose Studio 摆拍或其他扩展包动作，
 *       且在短反应动作播完后自动柔和淡出归还自然待机。</li>
 * </ul>
 */
public final class ShalinReactionController {

    private static final int GREET_COOLDOWN_TICKS = 480;      // 24s
    private static final int CROUCH_COOLDOWN_TICKS = 340;     // 17s
    private static final int SNACK_TEMPT_COOLDOWN_TICKS = 540;// 27s
    private static final int SNACK_FEED_COOLDOWN_TICKS = 80;  // 4s
    private static final int UNDERFOOT_COOLDOWN_TICKS = 280;  // 14s
    private static final int SEARCH_COOLDOWN_TICKS = 600;     // 30s
    private static final int CROUCH_WINDOW_TICKS = 50;        // 2.5s 内两次下蹲视为打招呼

    private static final String[] SNACK_FEED_KEYS = {
            "dialogue.gtsandbox_shalin.snack_feed.1",
            "dialogue.gtsandbox_shalin.snack_feed.2",
            "dialogue.gtsandbox_shalin.snack_feed.3"
    };
    private static final String[] SNACK_TEMPT_KEYS = {
            "dialogue.gtsandbox_shalin.snack_tempt.1",
            "dialogue.gtsandbox_shalin.snack_tempt.2"
    };
    private static final String[] CROUCH_GREET_KEYS = {
            "dialogue.gtsandbox_shalin.crouch_greet.1",
            "dialogue.gtsandbox_shalin.crouch_greet.2"
    };
    private static final String[] UNDERFOOT_KEYS = {
            "dialogue.gtsandbox_shalin.underfoot.1",
            "dialogue.gtsandbox_shalin.underfoot.2"
    };

    private static final Map<UUID, EntityReactionState> STATES = new ConcurrentHashMap<>();

    private ShalinReactionController() {
    }

    /**
     * 处理玩家普通右键互动（优先判断甜食投喂；未命中时返回 PASS 交由近距沟通轮盘）。
     */
    public static void handleInteract(GtsandboxAddonEvents.GiantessInteractEvent event) {
        GiantessDummyEntity giantess = event.getGiantess();
        Player player = event.getPlayer();
        if (giantess == null || player == null || !ShalinModelMatcher.isShalin(event.getModelId())) {
            return;
        }
        if (giantess.isIncapacitated() || giantess.areEyesClosed()
                || giantess.getPosture() == GiantessDummyEntity.POSTURE_CURL_SLEEP) {
            return;
        }
        ItemStack stack = event.getHeldItem();
        if (!isFavoriteTreat(stack)) {
            return;
        }

        // 客户端先预返回 SUCCESS 保证挥手反馈顺滑，真正消耗与状态变更全部在服务端执行
        if (giantess.level().isClientSide()) {
            event.setInteractionResult(InteractionResult.SUCCESS);
            return;
        }

        long now = giantess.level().getGameTime();
        EntityReactionState state = STATES.computeIfAbsent(giantess.getUUID(), k -> new EntityReactionState());
        if ((now - state.lastFeedTick) < SNACK_FEED_COOLDOWN_TICKS) {
            event.setInteractionResult(InteractionResult.CONSUME);
            return;
        }
        state.lastFeedTick = now;

        consumeOneTreat(player, event.getHand(), stack);
        if (giantess.getHealth() < giantess.getMaxHealth()) {
            giantess.heal(4.0F);
        }

        if (giantess.level() instanceof ServerLevel sl) {
            spawnFaceParticles(sl, giantess, ParticleTypes.HEART, 6);
            spawnFaceParticles(sl, giantess, ParticleTypes.HAPPY_VILLAGER, 5);
            speakReaction(
                    sl, giantess, event.getModelId(),
                    SNACK_FEED_KEYS,
                    GiantessDialogueTrigger.SURVIVAL_FED,
                    GiantessSoundSlot.VOICE_HAPPY,
                    SoundEvents.GENERIC_EAT,
                    0.85F, 1.06F
            );
        }

        if (canStartReactionClip(giantess, state, true)) {
            startReactionClip(giantess, state, ShalinActionClips.CLIP_SNACK_DELIGHT, now);
        }
        event.setInteractionResult(InteractionResult.CONSUME);
    }

    /**
     * 每服务端 tick 驱动沙林的反应生命周期、视野事件回应与近距玩家行为观察。
     */
    public static void handleServerTick(GtsandboxAddonEvents.GiantessServerTickEvent event) {
        ServerLevel level = event.getLevel();
        GiantessDummyEntity giantess = event.getGiantess();
        if (level == null || giantess == null) {
            return;
        }

        // 若实体切换为非沙林模型，及时淡出可能仍在播的沙林专属反应动作
        if (!ShalinModelMatcher.isShalin(event.getModelId())) {
            EntityReactionState old = STATES.remove(giantess.getUUID());
            if (old != null && old.activeClipId != null) {
                GiantessActionPlayer player = giantess.getActionPlayer();
                if (player.isPlayingClip(old.activeClipId)) {
                    player.stop(false);
                }
            }
            return;
        }

        long now = level.getGameTime();
        EntityReactionState state = STATES.computeIfAbsent(giantess.getUUID(), k -> new EntityReactionState());

        // 1. 维护当前正在播放的沙林反应动作：播完自动淡出，遇到高优先级状态立刻让权
        maintainActiveReactionClip(giantess, state, now);

        // 2. 睡眠/倒地/抓取/定向攻击/摆拍冻结期间一律静默，绝不强抢表现
        if (!isAwakeAndFree(giantess)) {
            return;
        }

        // 3. 响应视觉系统认知事件（脚下预警 / 发现主人 / 失联张望）
        GiantessVisionSystem.VisionEvent visionEvent = event.getVisionEvent();
        if (visionEvent != null) {
            handleVisionEvent(level, giantess, event.getModelId(), state, visionEvent, now);
        }

        // 4. 低频（每 4 tick = 0.2s）观察附近玩家：检测蹲起打招呼与甜食诱惑
        if ((giantess.tickCount & 3) == 0) {
            observeNearbyPlayers(level, giantess, event.getModelId(), state, now);
        }
    }

    public static void forget(UUID entityUuid) {
        if (entityUuid != null) {
            STATES.remove(entityUuid);
        }
    }

    private static void handleVisionEvent(
            ServerLevel level,
            GiantessDummyEntity giantess,
            String modelId,
            EntityReactionState state,
            GiantessVisionSystem.VisionEvent visionEvent,
            long now
    ) {
        switch (visionEvent) {
            case UNDERFOOT_ALERT -> {
                if ((now - state.lastUnderfootTick) >= UNDERFOOT_COOLDOWN_TICKS
                        && canStartReactionClip(giantess, state, true)) {
                    state.lastUnderfootTick = now;
                    startReactionClip(giantess, state, ShalinActionClips.CLIP_UNDERFOOT_STARTLE, now);
                    spawnFaceParticles(level, giantess, ParticleTypes.CLOUD, 5);
                    speakReaction(
                            level, giantess, modelId,
                            UNDERFOOT_KEYS,
                            GiantessDialogueTrigger.VISION_SPOTTED,
                            GiantessSoundSlot.VOICE_SURPRISE,
                            null,
                            0.85F, 1.05F
                    );
                }
            }
            case OWNER_SPOTTED -> {
                if ((now - state.lastGreetTick) >= GREET_COOLDOWN_TICKS
                        && isCalmStanding(giantess)
                        && canStartReactionClip(giantess, state, false)) {
                    state.lastGreetTick = now;
                    startReactionClip(giantess, state, ShalinActionClips.CLIP_HAPPY_GREET, now);
                    spawnFaceParticles(level, giantess, ParticleTypes.HAPPY_VILLAGER, 4);
                }
            }
            case OWNER_LOST -> {
                if ((now - state.lastSearchTick) >= SEARCH_COOLDOWN_TICKS
                        && isCalmStanding(giantess)
                        && canStartReactionClip(giantess, state, false)) {
                    state.lastSearchTick = now;
                    startReactionClip(giantess, state, ShalinActionClips.CLIP_SEARCH_LOOKAROUND, now);
                }
            }
            default -> {
                // 其他视野事件暂不做额外动作打断
            }
        }
    }

    private static void observeNearbyPlayers(
            ServerLevel level,
            GiantessDummyEntity giantess,
            String modelId,
            EntityReactionState state,
            long now
    ) {
        float scale = giantess.getGiantessScale();
        double observeRange = Math.max(9.0D, Math.min(36.0D, scale * 2.4D));
        double observeRangeSq = observeRange * observeRange;

        ServerPlayer closest = null;
        double closestDistSq = observeRangeSq;
        for (ServerPlayer candidate : level.players()) {
            if (!candidate.isAlive() || candidate.isSpectator()) {
                continue;
            }
            double distSq = candidate.distanceToSqr(giantess);
            if (distSq <= closestDistSq && isRoughlyInFront(giantess, candidate)) {
                closest = candidate;
                closestDistSq = distSq;
            }
        }
        if (closest == null) {
            state.trackedPlayerUuid = null;
            state.lastPlayerCrouching = false;
            state.crouchTransitions = 0;
            return;
        }

        if (!closest.getUUID().equals(state.trackedPlayerUuid)) {
            state.trackedPlayerUuid = closest.getUUID();
            state.lastPlayerCrouching = closest.isCrouching();
            state.crouchTransitions = 0;
            state.firstCrouchTick = now;
        } else {
            boolean crouchingNow = closest.isCrouching();
            if (crouchingNow && !state.lastPlayerCrouching) {
                if ((now - state.firstCrouchTick) > CROUCH_WINDOW_TICKS) {
                    state.firstCrouchTick = now;
                    state.crouchTransitions = 1;
                } else {
                    state.crouchTransitions++;
                }
            }
            state.lastPlayerCrouching = crouchingNow;
        }

        // 1. 玩家 2.5 秒内连续下蹲两次 -> 沙林开心挥手回礼
        if (state.crouchTransitions >= 2
                && (now - state.lastCrouchGreetTick) >= CROUCH_COOLDOWN_TICKS
                && isCalmStanding(giantess)
                && canStartReactionClip(giantess, state, false)) {
            state.crouchTransitions = 0;
            state.lastCrouchGreetTick = now;
            state.lastGreetTick = now;
            startReactionClip(giantess, state, ShalinActionClips.CLIP_HAPPY_GREET, now);
            spawnFaceParticles(level, giantess, ParticleTypes.HEART, 4);
            speakReaction(
                    level, giantess, modelId,
                    CROUCH_GREET_KEYS,
                    GiantessDialogueTrigger.VISION_SPOTTED,
                    GiantessSoundSlot.VOICE_HAPPY,
                    null,
                    0.82F, 1.04F
            );
            return;
        }

        // 2. 玩家手持甜点站在前方 -> 沙林好奇俯身歪头嗅嗅
        if ((now - state.lastSnackTemptTick) >= SNACK_TEMPT_COOLDOWN_TICKS
                && (isFavoriteTreat(closest.getMainHandItem()) || isFavoriteTreat(closest.getOffhandItem()))
                && isCalmStanding(giantess)
                && canStartReactionClip(giantess, state, false)) {
            state.lastSnackTemptTick = now;
            startReactionClip(giantess, state, ShalinActionClips.CLIP_CURIOUS_PEEK, now);
            spawnFaceParticles(level, giantess, ParticleTypes.HAPPY_VILLAGER, 4);
            speakReaction(
                    level, giantess, modelId,
                    SNACK_TEMPT_KEYS,
                    GiantessDialogueTrigger.VISION_SPOTTED,
                    GiantessSoundSlot.VOICE_HAPPY,
                    null,
                    0.76F, 1.08F
            );
        }
    }

    private static void maintainActiveReactionClip(
            GiantessDummyEntity giantess,
            EntityReactionState state,
            long now
    ) {
        if (state.activeClipId == null) {
            return;
        }
        GiantessActionPlayer player = giantess.getActionPlayer();
        if (!player.isPlayingClip(state.activeClipId)) {
            // 已被更高优先级动作或外部指令接管，清空自有追踪状态
            state.activeClipId = null;
            return;
        }

        boolean interrupted = !isAwakeAndFree(giantess)
                || (giantess.getPosture() != GiantessDummyEntity.POSTURE_STANDING
                && !ShalinActionClips.CLIP_SNACK_DELIGHT.equals(state.activeClipId));

        // 若实体突然大步走动，非急停反应动作及时淡出让回步态
        if (!interrupted && !ShalinActionClips.CLIP_UNDERFOOT_STARTLE.equals(state.activeClipId)) {
            Vec3 vel = giantess.getDeltaMovement();
            double horizSpeedSq = vel.x * vel.x + vel.z * vel.z;
            if (horizSpeedSq > 0.012D) {
                interrupted = true;
            }
        }

        boolean finished = !player.isPlaying() || (now - state.activeClipStartTick) >= 120;
        if (interrupted || finished) {
            player.stop(false);
            state.activeClipId = null;
        }
    }

    private static boolean isAwakeAndFree(GiantessDummyEntity giantess) {
        if (giantess.isIncapacitated()
                || giantess.areEyesClosed()
                || giantess.getPosture() == GiantessDummyEntity.POSTURE_CURL_SLEEP
                || giantess.getPosture() == GiantessDummyEntity.POSTURE_LYING
                || giantess.getGrabState() != GiantessDummyEntity.GRAB_IDLE
                || giantess.isDirectedAttackActive()) {
            return false;
        }
        GiantessActionPlayer player = giantess.getActionPlayer();
        if (player.isPoseStudioFrozen()) {
            return false;
        }
        return !giantess.wasRecentlyHurt(80);
    }

    private static boolean isCalmStanding(GiantessDummyEntity giantess) {
        if (giantess.getPosture() != GiantessDummyEntity.POSTURE_STANDING) {
            return false;
        }
        Vec3 vel = giantess.getDeltaMovement();
        return (vel.x * vel.x + vel.z * vel.z) < 0.008D;
    }

    private static boolean canStartReactionClip(
            GiantessDummyEntity giantess,
            EntityReactionState state,
            boolean allowOverrideOwnClip
    ) {
        GiantessActionPlayer player = giantess.getActionPlayer();
        if (!player.hasActiveClip()) {
            return true;
        }
        if (allowOverrideOwnClip && state.activeClipId != null && player.isPlayingClip(state.activeClipId)) {
            return true;
        }
        return false;
    }

    private static void startReactionClip(
            GiantessDummyEntity giantess,
            EntityReactionState state,
            String clipId,
            long now
    ) {
        if (giantess.getActionPlayer().playById(clipId, false, false)) {
            state.activeClipId = clipId;
            state.activeClipStartTick = now;
        }
    }

    private static boolean isRoughlyInFront(GiantessDummyEntity giantess, Player player) {
        double dx = player.getX() - giantess.getX();
        double dz = player.getZ() - giantess.getZ();
        double horizSq = dx * dx + dz * dz;
        if (horizSq < 0.04D) {
            return true;
        }
        double bodyRad = Math.toRadians(giantess.yBodyRot);
        double fx = -Math.sin(bodyRad);
        double fz = Math.cos(bodyRad);
        double dot = (dx * fx + dz * fz) / Math.sqrt(horizSq);
        // 前方约 ±100° 扇区（含两侧余光，不要求正死对脸）
        return dot >= -0.18D;
    }

    private static boolean isFavoriteTreat(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        return stack.is(Items.CAKE)
                || stack.is(Items.COOKIE)
                || stack.is(Items.PUMPKIN_PIE)
                || stack.is(Items.SWEET_BERRIES)
                || stack.is(Items.GLOW_BERRIES)
                || stack.is(Items.HONEY_BOTTLE)
                || stack.is(Items.GOLDEN_APPLE)
                || stack.is(Items.APPLE)
                || stack.is(Items.BREAD)
                || stack.is(Items.MILK_BUCKET);
    }

    private static void consumeOneTreat(Player player, InteractionHand hand, ItemStack stack) {
        if (player.getAbilities().instabuild) {
            return;
        }
        if (stack.is(Items.HONEY_BOTTLE)) {
            stack.shrink(1);
            ItemStack bottle = new ItemStack(Items.GLASS_BOTTLE);
            if (!player.getInventory().add(bottle)) {
                player.drop(bottle, false);
            }
        } else if (stack.is(Items.MILK_BUCKET)) {
            stack.shrink(1);
            ItemStack bucket = new ItemStack(Items.BUCKET);
            if (stack.isEmpty()) {
                player.setItemInHand(hand, bucket);
            } else if (!player.getInventory().add(bucket)) {
                player.drop(bucket, false);
            }
        } else {
            stack.shrink(1);
        }
    }

    private static void speakReaction(
            ServerLevel level,
            GiantessDummyEntity giantess,
            String modelId,
            String[] langKeys,
            GiantessDialogueTrigger pacingTrigger,
            GiantessSoundSlot voiceSlot,
            @Nullable net.minecraft.sounds.SoundEvent fallbackSound,
            float volume,
            float pitch
    ) {
        // 共享主模组统一发言节奏锁与情境门控，绝不与其他台词/情绪语音叠播抢麦
        if (!GiantessDialogueDispatcher.tryAcquireFallbackVoiceSlot(giantess, pacingTrigger)) {
            return;
        }
        float scale = giantess.getGiantessScale();
        double vx = giantess.getX();
        double vy = giantess.getEyeY();
        double vz = giantess.getZ();

        if (langKeys.length > 0) {
            String key = langKeys[giantess.getRandom().nextInt(langKeys.length)];
            Component message = Component.translatable(key);
            double hearingRadius = GiantessSoundResolver.computeHearingRadius(scale, true);
            double hearingRadiusSq = hearingRadius * hearingRadius;
            for (ServerPlayer listener : level.players()) {
                double dx = listener.getX() - vx;
                double dy = listener.getEyeY() - vy;
                double dz = listener.getZ() - vz;
                if (dx * dx + dy * dy + dz * dz <= hearingRadiusSq) {
                    listener.sendSystemMessage(message);
                }
            }
        }

        GiantessSoundResolver.playScaled(
                level,
                modelId,
                voiceSlot,
                vx, vy, vz,
                SoundSource.NEUTRAL,
                fallbackSound,
                volume,
                pitch,
                scale,
                true,
                giantess.getId(),
                AcousticSoundPackets.PRIORITY_VOICE_ACTION
        );
    }

    private static void spawnFaceParticles(
            ServerLevel level,
            GiantessDummyEntity giantess,
            ParticleOptions particle,
            int count
    ) {
        float scale = giantess.getGiantessScale();
        double spread = Math.max(0.35D, scale * 0.14D);
        level.sendParticles(
                particle,
                giantess.getX(),
                giantess.getEyeY(),
                giantess.getZ(),
                count,
                spread,
                Math.max(0.25D, scale * 0.08D),
                spread,
                0.02D
        );
    }

    private static final class EntityReactionState {
        @Nullable
        String activeClipId;
        long activeClipStartTick = Long.MIN_VALUE / 2;

        long lastFeedTick = Long.MIN_VALUE / 2;
        long lastGreetTick = Long.MIN_VALUE / 2;
        long lastCrouchGreetTick = Long.MIN_VALUE / 2;
        long lastSnackTemptTick = Long.MIN_VALUE / 2;
        long lastUnderfootTick = Long.MIN_VALUE / 2;
        long lastSearchTick = Long.MIN_VALUE / 2;

        @Nullable
        UUID trackedPlayerUuid;
        boolean lastPlayerCrouching;
        int crouchTransitions;
        long firstCrouchTick = Long.MIN_VALUE / 2;
    }
}
