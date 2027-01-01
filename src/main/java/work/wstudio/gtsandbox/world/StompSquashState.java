package work.wstudio.gtsandbox.world;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.network.EntitySquashPackets;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 原版全年龄生物压扁状态权威管理器（零客户端类引用）：
 * <ul>
 *   <li>踩踏命中后（含免伤模式）为目标施加物理压扁形变：垂直高度骤压、水平面积按体积守恒外扩；</li>
 *   <li>未致死（免伤开启或目标扛住伤害）时按压扁持续时长短暂贴地僵直，随后弹性恢复原状；</li>
 *   <li>致死时保持纸片压扁态并触发原版红闪 + 烟雾消散视觉，与血腥扩展包完全解耦兼容。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class StompSquashState {

    /** 压扁默认最短持续时间（tick，约 1.8 秒） */
    public static final int MIN_SQUASH_TICKS = 36;
    /** 压扁默认最长持续时间（tick，约 4.5 秒） */
    public static final int MAX_SQUASH_TICKS = 90;
    /** 压扁解除前的弹性回弹过渡时长（tick，约 0.65 秒） */
    public static final int RECOVER_TICKS = 13;
    /** 致死压扁的客户端保持时长（tick，覆盖原版 20 tick 死亡红闪与消散烟雾动画） */
    public static final int LETHAL_SQUASH_TICKS = 26;
    /** 最大水平移动阻尼系数（完全压扁时短暂限制位移） */
    private static final double PINNED_HORIZ_DAMP = 0.25D;

    /** 服务端跟踪的单实体压扁状态。 */
    private static final class ServerSquashEntry {
        int remainingTicks;
        int totalTicks;
        float targetSquash;      // 目标压扁强度 [0.25, 0.94]，越大越扁
        boolean lethal;          // 是否已致死（保持纸片态直至原版死亡烟雾消散）
        boolean softPinned;      // 是否处于贴地短暂受压减速期

        ServerSquashEntry(int durationTicks, float targetSquash, boolean lethal, boolean softPinned) {
            this.remainingTicks = durationTicks;
            this.totalTicks = Math.max(1, durationTicks);
            this.targetSquash = targetSquash;
            this.lethal = lethal;
            this.softPinned = softPinned;
        }
    }

    private static final Map<UUID, ServerSquashEntry> SERVER_STATES = new ConcurrentHashMap<>();

    private StompSquashState() {
    }

    /**
     * 为被踩中的生物施加压扁状态并同步至附近所有客户端。
     *
     * @param level         服务端世界
     * @param target        被踩中的生物（含玩家）
     * @param squashRatio   目标压扁强度（0.25 轻压 ~ 0.94 极扁）
     * @param durationTicks 持续时长（tick）
     * @param lethal        本次踩踏是否直接致死
     * @param impactPos     落脚冲击点（用于补充贴地烟雾粒子）
     */
    public static void applySquash(
            ServerLevel level,
            LivingEntity target,
            float squashRatio,
            int durationTicks,
            boolean lethal,
            Vec3 impactPos
    ) {
        if (level == null || target == null) {
            return;
        }
        float clampedSquash = Mth.clamp(squashRatio, 0.25F, 0.94F);
        int clampedDuration = lethal
                ? LETHAL_SQUASH_TICKS
                : Mth.clamp(durationTicks, MIN_SQUASH_TICKS, MAX_SQUASH_TICKS);

        UUID uuid = target.getUUID();
        ServerSquashEntry existing = SERVER_STATES.get(uuid);
        if (existing != null) {
            existing.remainingTicks = Math.max(existing.remainingTicks, clampedDuration);
            existing.totalTicks = Math.max(existing.totalTicks, clampedDuration);
            existing.targetSquash = Math.max(existing.targetSquash, clampedSquash);
            existing.lethal = existing.lethal || lethal;
            existing.softPinned = !existing.lethal && clampedSquash >= 0.55F;
        } else {
            SERVER_STATES.put(uuid, new ServerSquashEntry(
                    clampedDuration, clampedSquash, lethal, !lethal && clampedSquash >= 0.55F
            ));
        }

        // 1. 广播压扁同步包，驱动所有可见客户端立刻压扁模型（玩家自身同步压低视角）
        EntitySquashPackets.broadcastSquash(level, target, clampedSquash, clampedDuration, lethal);

        // 2. 全年龄贴地尘雾与闷响反馈
        spawnSquashFeedback(level, target, clampedSquash, lethal, impactPos);
    }

    /** 查询目标当前是否仍处于服务端压扁态。 */
    public static boolean isSquashed(LivingEntity entity) {
        if (entity == null) {
            return false;
        }
        ServerSquashEntry entry = SERVER_STATES.get(entity.getUUID());
        return entry != null && entry.remainingTicks > 0;
    }

    /** 返回服务端当前压扁归一化系数 [0, 1]（0 = 正常，1 = 达到最大压扁）。 */
    public static float getSquashFactor(LivingEntity entity) {
        if (entity == null) {
            return 0.0F;
        }
        ServerSquashEntry entry = SERVER_STATES.get(entity.getUUID());
        if (entry == null || entry.remainingTicks <= 0) {
            return 0.0F;
        }
        if (entry.lethal || entry.remainingTicks > RECOVER_TICKS) {
            return entry.targetSquash;
        }
        float t = entry.remainingTicks / (float) RECOVER_TICKS;
        return entry.targetSquash * Mth.clamp(t * t, 0.0F, 1.0F);
    }

    /** 清除指定实体的压扁记录。 */
    public static void clear(UUID uuid) {
        if (uuid != null) {
            SERVER_STATES.remove(uuid);
        }
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || SERVER_STATES.isEmpty()) {
            return;
        }
        var server = event.getServer();
        if (server == null) {
            return;
        }
        Iterator<Map.Entry<UUID, ServerSquashEntry>> it = SERVER_STATES.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, ServerSquashEntry> mapEntry = it.next();
            ServerSquashEntry state = mapEntry.getValue();
            state.remainingTicks--;
            if (state.remainingTicks <= 0) {
                it.remove();
                continue;
            }
            if (!state.softPinned || state.remainingTicks <= RECOVER_TICKS) {
                continue;
            }
            // 未致死且尚处于受压期：给予温和贴地阻尼，避免被踩扁后立刻高速滑走
            for (ServerLevel level : server.getAllLevels()) {
                if (level.getEntity(mapEntry.getKey()) instanceof LivingEntity living && living.isAlive()) {
                    Vec3 vel = living.getDeltaMovement();
                    living.setDeltaMovement(vel.x * PINNED_HORIZ_DAMP, Math.min(vel.y, 0.0D), vel.z * PINNED_HORIZ_DAMP);
                    if (living instanceof ServerPlayer player) {
                        player.hurtMarked = true;
                    }
                    break;
                }
            }
        }
    }

    @SubscribeEvent
    public static void onLivingDeath(LivingDeathEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity.level().isClientSide()) {
            return;
        }
        ServerSquashEntry entry = SERVER_STATES.get(entity.getUUID());
        if (entry != null && !entry.lethal && entity.level() instanceof ServerLevel serverLevel) {
            entry.lethal = true;
            entry.remainingTicks = LETHAL_SQUASH_TICKS;
            entry.targetSquash = Math.max(entry.targetSquash, 0.88F);
            EntitySquashPackets.broadcastSquash(serverLevel, entity, entry.targetSquash, LETHAL_SQUASH_TICKS, true);
        }
    }

    @SubscribeEvent
    public static void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            SERVER_STATES.remove(player.getUUID());
            EntitySquashPackets.broadcastSquash(player.serverLevel(), player, 0.0F, 0, false);
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        SERVER_STATES.remove(event.getEntity().getUUID());
    }

    private static void spawnSquashFeedback(
            ServerLevel level,
            LivingEntity target,
            float squashRatio,
            boolean lethal,
            Vec3 impactPos
    ) {
        double x = target.getX();
        double y = target.getY() + 0.12D;
        double z = target.getZ();
        double spread = Math.max(0.28D, target.getBbWidth() * 0.55D);

        if (lethal) {
            // 全年龄原版致死风格：压扁 + 原版红闪 + 环状贴地白烟消散
            int smokeCount = Mth.clamp(Math.round(10.0F + target.getBbWidth() * 8.0F), 10, 26);
            level.sendParticles(
                    ParticleTypes.POOF,
                    x, y, z,
                    smokeCount, spread, 0.08D, spread, 0.06D
            );
            level.sendParticles(
                    ParticleTypes.CLOUD,
                    x, y + 0.05D, z,
                    Math.max(4, smokeCount / 3), spread * 0.85D, 0.04D, spread * 0.85D, 0.04D
            );
            level.playSound(
                    null, x, y, z,
                    SoundEvents.SLIME_SQUISH, SoundSource.NEUTRAL,
                    0.65F, 0.72F + level.random.nextFloat() * 0.18F
            );
        } else {
            // 非致死/免伤压扁：轻量贴地气浪与软弹闷响
            int puffCount = Mth.clamp(Math.round(4.0F + squashRatio * 6.0F), 4, 10);
            level.sendParticles(
                    ParticleTypes.POOF,
                    x, y, z,
                    puffCount, spread * 0.75D, 0.04D, spread * 0.75D, 0.03D
            );
            if (impactPos != null) {
                level.playSound(
                        null, x, y, z,
                        SoundEvents.SLIME_SQUISH_SMALL, SoundSource.NEUTRAL,
                        0.45F, 0.85F + level.random.nextFloat() * 0.25F
                );
            }
        }
    }
}
