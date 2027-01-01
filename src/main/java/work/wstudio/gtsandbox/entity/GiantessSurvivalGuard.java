package work.wstudio.gtsandbox.entity;

import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.level.levelgen.Heightmap;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.api.dialogue.GiantessDialogueDispatcher;
import work.wstudio.gtsandbox.api.dialogue.GiantessDialogueTrigger;
import work.wstudio.gtsandbox.api.pose.ActionClipCatalog;
import work.wstudio.gtsandbox.api.sound.GiantessSoundResolver;
import work.wstudio.gtsandbox.api.sound.GiantessSoundSlot;
import work.wstudio.gtsandbox.network.AcousticSoundPackets;

/**
 * 巨大娘不死保护与紧急缩尺守护模块（纯服务端权威，零客户端引用）：
 * <ul>
 *   <li>常规致命伤害拦截：血量钳位至 {@code 1.0F}，进入 {@code INCAPACITATED} 无力倒地休眠态并播放内置倒地喘息动作，
 *       保留 OBB 碰撞与外貌，停止主动移动与攻击，绝不触发原版死亡、掉落或消失；</li>
 *   <li>温情恢复机制：倒地后缓慢自然回血，玩家右键喂食甜品/蜜瓶/金苹果或使用治疗药水可加速恢复并搀扶起身；</li>
 *   <li>持续环境致命伤害（岩浆/火焰/虚空/窒息/挤压/溺水）：触发紧急能量缩尺，将体型能量转化为护盾与回血，
 *       严守 {@link GiantessDummyEntity#MIN_SCALE} ({@code 1.5F}) 下限；若跌入虚空则同步拉升至安全高度。</li>
 * </ul>
 */
public final class GiantessSurvivalGuard {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 倒地休眠自然恢复速率（每 20 tick 回复的血量） */
    private static final float PASSIVE_REGEN_PER_SEC = 0.5F;
    /** 自动起身所需的最低生命比例（40%） */
    private static final float AUTO_REVIVE_HEALTH_RATIO = 0.40F;
    /** 紧急缩尺触发冷却（ticks，防止同一秒连续扣尺） */
    private static final int EMERGENCY_SHRINK_COOLDOWN_TICKS = 40;
    /** 单次紧急缩尺倍率（缩至当前尺度的 72%） */
    private static final float EMERGENCY_SHRINK_FACTOR = 0.72F;

    private int emergencyShrinkCooldown;
    private int hurtVoiceCooldown;

    /**
     * 拦截伤害判定：返回 {@code true} 表示本次伤害已被守护模块完全吸收/改写，调用方应跳过原版致命流程。
     */
    public boolean interceptDamage(GiantessDummyEntity giantess, DamageSource source, float amount) {
        if (giantess.level().isClientSide() || amount <= 0.0F) {
            return false;
        }
        // 允许管理员 /kill 或创造模式外挂级强制指令以外的常规伤害全部受不死守护
        boolean isVoid = source.is(DamageTypes.FELL_OUT_OF_WORLD);
        boolean isEnvironmental = isEnvironmentalDamage(source);
        if (amount >= 1.0F) {
            giantess.markHurtNow();
        }

        // 已处于倒地休眠态：吸收非虚空致命伤，避免反复触发死亡；虚空则紧急拉升
        if (giantess.isIncapacitated()) {
            if (isVoid) {
                this.rescueFromVoid(giantess);
                return true;
            }
            if (isEnvironmental) {
                this.tryEmergencyShrink(giantess, source, true);
                return true;
            }
            // 倒地状态受击时保持 1.0F 血量，不再死亡；仅在节奏允许时偶发轻痛反应
            if (amount >= 2.0F) {
                this.playSurvivalVoice(giantess, null, GiantessDialogueTrigger.SURVIVAL_HURT,
                        GiantessSoundSlot.VOICE_HURT, SoundEvents.PLAYER_HURT, 0.55F, 1.05F,
                        giantess.getGiantessScale(), AcousticSoundPackets.PRIORITY_VOICE_ACTION);
            }
            if (giantess.getHealth() <= 1.5F) {
                giantess.setHealth(1.0F);
                return true;
            }
            return false;
        }

        // 预判是否致命（先判致命再播吃痛，杜绝致命一击同时叠播 VOICE_HURT 与 VOICE_SOB！）
        boolean wouldBeFatal = (giantess.getHealth() - amount) <= 1.0F;
        if (isVoid) {
            this.tryEmergencyShrink(giantess, source, true);
            this.rescueFromVoid(giantess);
            return true;
        }
        if (wouldBeFatal) {
            if (isEnvironmental && this.tryEmergencyShrink(giantess, source, false)) {
                return true;
            }
            this.enterIncapacitated(giantess, true);
            return true;
        }

        // 非致命受击：通过统一语音调度器节流播报吃痛反应
        if (this.hurtVoiceCooldown <= 0 && amount >= 2.0F) {
            this.hurtVoiceCooldown = 40;
            this.playSurvivalVoice(giantess, null, GiantessDialogueTrigger.SURVIVAL_HURT,
                    GiantessSoundSlot.VOICE_HURT, SoundEvents.PLAYER_HURT, 0.55F, 1.05F,
                    giantess.getGiantessScale(), AcousticSoundPackets.PRIORITY_VOICE_ACTION);
        }
        return false;
    }

    /**
     * 服务端每 tick 驱动不死守护：冷却递减、倒地冻结与自然回血、自动起身与环境脱离。
     */
    public void tickServer(GiantessDummyEntity giantess) {
        if (giantess.level().isClientSide()) {
            return;
        }
        if (this.emergencyShrinkCooldown > 0) {
            this.emergencyShrinkCooldown--;
        }
        if (this.hurtVoiceCooldown > 0) {
            this.hurtVoiceCooldown--;
        }

        // 虚空兜底保护：若跌破世界最低建筑高度 -24，自动紧急缩尺并拉回安全地面
        if (giantess.getY() < giantess.level().getMinBuildHeight() - 24) {
            this.tryEmergencyShrink(giantess, giantess.damageSources().fellOutOfWorld(), true);
            this.rescueFromVoid(giantess);
        }

        if (!giantess.isIncapacitated()) {
            return;
        }

        // 倒地休眠态维持：停止导航与水平位移、确保播放内置倒地动作、缓慢自然回血
        giantess.getNavigation().stop();
        giantess.setDeltaMovement(0.0D, Math.min(0.0D, giantess.getDeltaMovement().y), 0.0D);

        GiantessActionPlayer player = giantess.getActionPlayer();
        if (!player.isPlayingClip(ActionClipCatalog.CLIP_INCAPACITATED)) {
            player.playById(ActionClipCatalog.CLIP_INCAPACITATED, true, false);
        }

        if ((giantess.tickCount % 20) == 0) {
            float maxHp = giantess.getMaxHealth();
            float nextHp = Math.min(maxHp, giantess.getHealth() + PASSIVE_REGEN_PER_SEC);
            giantess.setHealth(nextHp);
            if (nextHp >= maxHp * AUTO_REVIVE_HEALTH_RATIO) {
                this.revive(giantess, null);
            }
        }
    }

    /**
     * 进入 {@code INCAPACITATED} 无力倒地休眠态。
     */
    public void enterIncapacitated(GiantessDummyEntity giantess, boolean notifyOwner) {
        if (giantess.level().isClientSide()) {
            return;
        }
        giantess.setHealth(Math.max(1.0F, Math.min(giantess.getHealth(), 1.0F)));
        giantess.clearFire();
        if (giantess.getGrabState() != GiantessDummyEntity.GRAB_IDLE) {
            giantess.releaseImmediately(false);
        }
        giantess.stopMovement();
        giantess.setIncapacitated(true);
        giantess.getActionPlayer().playById(ActionClipCatalog.CLIP_INCAPACITATED, true, false);
        this.playSurvivalVoice(giantess, null, GiantessDialogueTrigger.SURVIVAL_INCAPACITATED,
                GiantessSoundSlot.VOICE_SOB, null, 0.85F, 1.0F,
                giantess.getGiantessScale(), AcousticSoundPackets.PRIORITY_VOICE_CRITICAL);

        if (giantess.level() instanceof ServerLevel sl) {
            sl.sendParticles(
                    ParticleTypes.CLOUD,
                    giantess.getX(), giantess.getY() + giantess.getGiantessScale() * 0.45D, giantess.getZ(),
                    16, giantess.getGiantessScale() * 0.25D, 0.3D, giantess.getGiantessScale() * 0.25D, 0.03D
            );
            if (notifyOwner) {
                ServerPlayer owner = resolveOwner(sl, giantess);
                if (owner != null) {
                    owner.displayClientMessage(
                            Component.translatable("gtsandbox.message.survival.incapacitated"), true);
                }
            }
        }
        LOGGER.info("[GTSandbox][Survival] 巨大娘 {} 进入无力倒地休眠态（不死保护生效）", giantess.getUUID());
    }

    /**
     * 从倒地休眠态恢复站起。
     */
    public void revive(GiantessDummyEntity giantess, @org.jetbrains.annotations.Nullable Player helper) {
        if (giantess.level().isClientSide() || !giantess.isIncapacitated()) {
            return;
        }
        giantess.setIncapacitated(false);
        giantess.setHealth(Math.max(giantess.getHealth(), giantess.getMaxHealth() * 0.50F));
        if (giantess.getActionPlayer().isPlayingClip(ActionClipCatalog.CLIP_INCAPACITATED)) {
            giantess.getActionPlayer().stop(false);
        }
        this.playSurvivalVoice(giantess, helper, GiantessDialogueTrigger.SURVIVAL_REVIVED,
                GiantessSoundSlot.VOICE_RELIEF, SoundEvents.EXPERIENCE_ORB_PICKUP, 0.70F, 1.05F,
                giantess.getGiantessScale(), AcousticSoundPackets.PRIORITY_VOICE_CRITICAL);
        if (giantess.level() instanceof ServerLevel sl) {
            sl.sendParticles(
                    ParticleTypes.HEART,
                    giantess.getX(), giantess.getEyeY(), giantess.getZ(),
                    8, giantess.getGiantessScale() * 0.20D, 0.4D, giantess.getGiantessScale() * 0.20D, 0.02D
            );
            ServerPlayer notifyTarget = helper instanceof ServerPlayer sp ? sp : resolveOwner(sl, giantess);
            if (notifyTarget != null) {
                notifyTarget.displayClientMessage(
                        Component.translatable("gtsandbox.message.survival.revived"), true);
            }
        }
        LOGGER.info("[GTSandbox][Survival] 巨大娘 {} 已从倒地休眠态恢复起身", giantess.getUUID());
    }

    /**
     * 处理玩家右键喂食甜品或治疗药水以加速倒地恢复。
     */
    public InteractionResult tryFeedOrHeal(GiantessDummyEntity giantess, Player player, InteractionHand hand) {
        if (!giantess.isIncapacitated()) {
            return InteractionResult.PASS;
        }
        ItemStack stack = player.getItemInHand(hand);
        float healAmount = getRecoveryHealAmount(stack);
        if (healAmount <= 0.0F) {
            return InteractionResult.PASS;
        }
        if (giantess.level().isClientSide()) {
            return InteractionResult.SUCCESS;
        }

        float nextHp = Math.min(giantess.getMaxHealth(), giantess.getHealth() + healAmount);
        giantess.setHealth(nextHp);
        if (!player.getAbilities().instabuild) {
            if (stack.is(Items.HONEY_BOTTLE) || stack.is(Items.POTION)) {
                stack.shrink(1);
                ItemStack bottle = new ItemStack(Items.GLASS_BOTTLE);
                if (!player.getInventory().add(bottle)) {
                    player.drop(bottle, false);
                }
            } else {
                stack.shrink(1);
            }
        }
        if (giantess.level() instanceof ServerLevel sl) {
            sl.sendParticles(
                    ParticleTypes.HEART,
                    giantess.getX(), giantess.getEyeY(), giantess.getZ(),
                    5, 0.4D, 0.4D, 0.4D, 0.02D
            );
        }
        if (nextHp >= giantess.getMaxHealth() * AUTO_REVIVE_HEALTH_RATIO) {
            this.revive(giantess, player);
        } else {
            this.playSurvivalVoice(giantess, player, GiantessDialogueTrigger.SURVIVAL_FED,
                    GiantessSoundSlot.VOICE_HAPPY, null, 0.85F, 1.0F,
                    giantess.getGiantessScale(), AcousticSoundPackets.PRIORITY_VOICE_ACTION);
            if (player instanceof ServerPlayer sp) {
                int pct = Mth.clamp(Math.round((nextHp / giantess.getMaxHealth()) * 100.0F), 1, 100);
                sp.displayClientMessage(
                        Component.translatable("gtsandbox.message.survival.fed_progress", pct), true);
            }
        }
        return InteractionResult.CONSUME;
    }

    /**
     * 紧急能量缩尺：在持续环境致命伤害下将多余尺度能量转化为护盾、抗火/水下呼吸与回血，
     * 严格下限为 {@link GiantessDummyEntity#MIN_SCALE} ({@code 1.5F})。
     */
    private boolean tryEmergencyShrink(GiantessDummyEntity giantess, DamageSource source, boolean forceProtect) {
        if (!forceProtect && this.emergencyShrinkCooldown > 0) {
            return true;
        }
        float curScale = giantess.getGiantessScale();
        float nextScale = Math.max(GiantessDummyEntity.MIN_SCALE, curScale * EMERGENCY_SHRINK_FACTOR);
        boolean actuallyShrank = (curScale - nextScale) > 0.05F;
        if (actuallyShrank) {
            giantess.setGiantessScale(nextScale);
        }
        this.emergencyShrinkCooldown = EMERGENCY_SHRINK_COOLDOWN_TICKS;
        this.playSurvivalVoice(giantess, null, GiantessDialogueTrigger.SURVIVAL_SHRINK,
                GiantessSoundSlot.VOICE_SURPRISE, null, 0.90F, 1.0F,
                nextScale, AcousticSoundPackets.PRIORITY_VOICE_CRITICAL);

        // 授予短时护盾与环境抗性
        giantess.setHealth(Math.max(giantess.getHealth(), giantess.getMaxHealth() * 0.35F));
        giantess.clearFire();
        giantess.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 120, 2, false, true));
        giantess.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 100, 1, false, true));
        if (source.is(DamageTypeTags.IS_FIRE)) {
            giantess.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 200, 0, false, true));
        }
        if (source.is(DamageTypeTags.IS_DROWNING)) {
            giantess.addEffect(new MobEffectInstance(MobEffects.WATER_BREATHING, 200, 0, false, true));
            giantess.setAirSupply(giantess.getMaxAirSupply());
        }

        if (giantess.level() instanceof ServerLevel sl) {
            sl.sendParticles(
                    ParticleTypes.ENCHANT,
                    giantess.getX(), giantess.getY() + nextScale * 0.8D, giantess.getZ(),
                    28, nextScale * 0.35D, nextScale * 0.45D, nextScale * 0.35D, 0.1D
            );
            ServerPlayer owner = resolveOwner(sl, giantess);
            if (owner != null) {
                owner.displayClientMessage(
                        Component.translatable(
                                "gtsandbox.message.survival.emergency_shrink",
                                String.format(java.util.Locale.ROOT, "%.1f", nextScale)),
                        true);
            }
        }
        LOGGER.info("[GTSandbox][Survival] 巨大娘 {} 触发紧急缩尺保护: {}x -> {}x",
                giantess.getUUID(), String.format(java.util.Locale.ROOT, "%.2f", curScale),
                String.format(java.util.Locale.ROOT, "%.2f", nextScale));
        return true;
    }

    private void playSurvivalVoice(
            GiantessDummyEntity giantess,
            @org.jetbrains.annotations.Nullable Player target,
            GiantessDialogueTrigger trigger,
            GiantessSoundSlot fallbackSlot,
            @org.jetbrains.annotations.Nullable net.minecraft.sounds.SoundEvent vanillaFallback,
            float volume,
            float pitch,
            float scale,
            int priority
    ) {
        String modelId = giantess.getModelPreset();
        if (GiantessDialogueDispatcher.hasConfiguredTrigger(modelId, trigger)) {
            GiantessDialogueDispatcher.tryTrigger(giantess, modelId, target, trigger);
            return;
        }
        if (!GiantessDialogueDispatcher.tryAcquireFallbackVoiceSlot(giantess, trigger)) {
            return;
        }
        GiantessSoundResolver.playScaled(
                giantess.level(),
                modelId,
                fallbackSlot,
                giantess.getX(), giantess.getEyeY(), giantess.getZ(),
                SoundSource.NEUTRAL,
                vanillaFallback,
                volume, pitch,
                scale,
                true,
                giantess.getId(),
                priority
        );
    }

    private void rescueFromVoid(GiantessDummyEntity giantess) {
        if (!(giantess.level() instanceof ServerLevel sl)) {
            return;
        }
        BlockPos surface = sl.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, giantess.blockPosition());
        double safeY = Math.max(sl.getMinBuildHeight() + 16.0D, surface.getY() + 2.0D);
        giantess.setDeltaMovement(0.0D, 0.0D, 0.0D);
        giantess.fallDistance = 0.0F;
        giantess.teleportSafelyTo(giantess.getX(), safeY, giantess.getZ());
    }

    private static boolean isEnvironmentalDamage(DamageSource source) {
        return source.is(DamageTypeTags.IS_FIRE)
                || source.is(DamageTypeTags.IS_DROWNING)
                || source.is(DamageTypes.IN_WALL)
                || source.is(DamageTypes.CRAMMING)
                || source.is(DamageTypes.FELL_OUT_OF_WORLD);
    }

    private static float getRecoveryHealAmount(ItemStack stack) {
        if (stack.isEmpty()) {
            return 0.0F;
        }
        Item item = stack.getItem();
        if (item == Items.GOLDEN_APPLE || item == Items.ENCHANTED_GOLDEN_APPLE) {
            return 100.0F;
        }
        if (item == Items.CAKE || item == Items.PUMPKIN_PIE) {
            return 45.0F;
        }
        if (item == Items.HONEY_BOTTLE || item == Items.COOKIE
                || item == Items.SWEET_BERRIES || item == Items.GLOW_BERRIES) {
            return 30.0F;
        }
        if (item == Items.POTION) {
            for (MobEffectInstance effect : PotionUtils.getMobEffects(stack)) {
                if (effect.getEffect() == MobEffects.HEAL || effect.getEffect() == MobEffects.REGENERATION) {
                    return 60.0F;
                }
            }
        }
        return 0.0F;
    }

    @org.jetbrains.annotations.Nullable
    private static ServerPlayer resolveOwner(ServerLevel level, GiantessDummyEntity giantess) {
        java.util.UUID ownerId = giantess.getOwnerUuid();
        if (ownerId == null) {
            return null;
        }
        return level.getServer().getPlayerList().getPlayer(ownerId);
    }
}
