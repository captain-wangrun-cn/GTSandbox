package work.wstudio.gtsandbox.physics;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingFallEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import work.wstudio.gtsandbox.Gtsandbox;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 巨大娘物理交互统一事件中心（零客户端类引用，双端状态表严格隔离）：
 * <ol>
 *   <li><b>泰坦级低阻高空弹道飞行</b>：巨力抛掷出手后，按体型与力度自适应的
 *       {@link BallisticProfile} 同时补偿水平空气阻力与垂直重力（原版 {@code 0.91} 与 {@code (vy - 0.08) * 0.98}），
 *       直到真实着地、入水、攀爬、切飞行、撞墙或满 {@code ballisticTicks}；</li>
 *   <li><b>温柔放下免摔护盾</b>：通过 {@link LivingFallEvent} 拦截落地瞬间摔伤结算，
 *       避免玩家在实体 tick 执行清零 {@code fallDistance} 之前意外摔死。</li>
 * </ol>
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class GiantessPhysicsEvents {

    /** 巨娘抛掷默认低阻弹道水平空气阻力（兼容旧调用方） */
    public static final double BALLISTIC_HORIZ_DRAG = 0.985D;
    /** 原版玩家/生物空中水平空气阻力 */
    public static final double VANILLA_AIR_DRAG = 0.91D;
    /** 原版玩家/生物每 tick 重力加速度 */
    public static final double VANILLA_GRAVITY = 0.08D;
    /** 原版玩家/生物空中垂直阻力 */
    public static final double VANILLA_VERT_DRAG = 0.98D;
    /** 每 tick 抵消原版阻力并恢复为 {@value #BALLISTIC_HORIZ_DRAG} 的默认补偿倍率 */
    public static final double DRAG_COMPENSATION = BALLISTIC_HORIZ_DRAG / VANILLA_AIR_DRAG;
    /** 默认低阻弹道飞行持续上限（ticks） */
    public static final int DEFAULT_BALLISTIC_TICKS = 140;
    /** 最大低阻弹道飞行持续上限（ticks） */
    public static final int MAX_BALLISTIC_TICKS = 380;
    /** 补偿后的水平速度安全上限（避免逼近 MC 10.0 格/tick 限速触发拉回） */
    public static final double MAX_BALLISTIC_HORIZ_SPEED = 9.4D;
    /** 补偿后的总速度安全上限（杜绝服务端 moved too quickly 拉回） */
    public static final double MAX_BALLISTIC_SPEED = 9.4D;

    /**
     * 单次抛掷的弹道物理参数结构体（预览白线、落点预测与双端实飞 100% 共用同一份步进公式）。
     */
    public record BallisticProfile(
            double horizDrag,
            double effectiveGravity,
            double vertDrag,
            int ballisticTicks
    ) {
        public static final BallisticProfile DEFAULT = new BallisticProfile(
                BALLISTIC_HORIZ_DRAG, VANILLA_GRAVITY, VANILLA_VERT_DRAG, DEFAULT_BALLISTIC_TICKS);

        /**
         * 单 tick 弹道速度步进（前 {@code ballisticTicks} tick 采用自适应高空弹道参数，之后回落原版阻力与重力）。
         */
        public Vec3 stepVelocity(Vec3 vel, int stepIndex) {
            double hDrag = stepIndex < this.ballisticTicks ? this.horizDrag : VANILLA_AIR_DRAG;
            double grav = stepIndex < this.ballisticTicks ? this.effectiveGravity : VANILLA_GRAVITY;
            double vDrag = stepIndex < this.ballisticTicks ? this.vertDrag : VANILLA_VERT_DRAG;
            return new Vec3(vel.x * hDrag, (vel.y - grav) * vDrag, vel.z * hDrag);
        }
    }

    private static final class BallisticState {
        final BallisticProfile profile;
        int remainingTicks;
        int elapsedTicks;
        boolean travelTicked;

        BallisticState(BallisticProfile profile) {
            this.profile = profile;
            this.remainingTicks = Math.max(1, profile.ballisticTicks());
            this.elapsedTicks = 0;
            this.travelTicked = false;
        }
    }

    private record FallShield(long expireMs) {
    }

    private static final Map<UUID, BallisticState> CLIENT_BALLISTIC = new ConcurrentHashMap<>();
    private static final Map<UUID, BallisticState> SERVER_BALLISTIC = new ConcurrentHashMap<>();
    private static final Map<UUID, FallShield> SERVER_GENTLE_FALL_SHIELD = new ConcurrentHashMap<>();

    private GiantessPhysicsEvents() {
    }

    /**
     * 按体型倍率（1.5x~500x）与抛掷力度（0.50~2.00）解算泰坦级抛射初速度（格/tick，封顶 9.4）。
     */
    public static double sampleThrowSpeed(float scale, float powerMultiplier) {
        double s = Mth.clamp(scale, 1.5D, 500.0D);
        double p = Mth.clamp(powerMultiplier, 0.50D, 2.00D);
        double vLow = lerpScaleSpeed(s, 1.10D, 1.80D, 2.90D, 3.80D, 5.00D);
        double vMid = lerpScaleSpeed(s, 1.80D, 2.70D, 5.60D, 6.80D, 8.20D);
        double vHigh = lerpScaleSpeed(s, 2.80D, 4.50D, 8.80D, 9.20D, 9.40D);
        if (p <= 1.0D) {
            return Mth.lerp((p - 0.50D) / 0.50D, vLow, vMid);
        }
        return Mth.lerp(p - 1.0D, vMid, vHigh);
    }

    /**
     * 按体型倍率（1.5x~500x）与抛掷力度（0.50~2.00）生成自适应高空弹道物理参数。
     */
    public static BallisticProfile computeBallisticProfile(float scale, float powerMultiplier) {
        double s = Mth.clamp(scale, 1.5D, 500.0D);
        double p = Mth.clamp(powerMultiplier, 0.50D, 2.00D);

        double dragLow = lerpScaleValue(s, 0.980D, 0.980D, 0.987D, 0.990D, 0.9945D);
        double dragMid = lerpScaleValue(s, 0.984D, 0.985D, 0.994D, 0.9965D, 0.9985D);
        double dragHigh = lerpScaleValue(s, 0.990D, 0.990D, 0.997D, 0.9985D, 0.9992D);

        double gravLow = lerpScaleValue(s, 0.075D, 0.075D, 0.060D, 0.055D, 0.036D);
        double gravMid = lerpScaleValue(s, 0.070D, 0.070D, 0.042D, 0.030D, 0.018D);
        double gravHigh = lerpScaleValue(s, 0.062D, 0.062D, 0.028D, 0.019D, 0.012D);

        double ticksLow = lerpScaleValue(s, 120.0D, 130.0D, 190.0D, 220.0D, 280.0D);
        double ticksMid = lerpScaleValue(s, 150.0D, 160.0D, 260.0D, 310.0D, 360.0D);
        double ticksHigh = lerpScaleValue(s, 190.0D, 200.0D, 330.0D, 380.0D, 380.0D);

        double drag;
        double grav;
        double ticksRaw;
        if (p <= 1.0D) {
            double t = (p - 0.50D) / 0.50D;
            drag = Mth.lerp(t, dragLow, dragMid);
            grav = Mth.lerp(t, gravLow, gravMid);
            ticksRaw = Mth.lerp(t, ticksLow, ticksMid);
        } else {
            double t = p - 1.0D;
            drag = Mth.lerp(t, dragMid, dragHigh);
            grav = Mth.lerp(t, gravMid, gravHigh);
            ticksRaw = Mth.lerp(t, ticksMid, ticksHigh);
        }
        double vertDrag = Mth.lerp(Mth.clamp((s - 10.0D) / 40.0D, 0.0D, 1.0D), VANILLA_VERT_DRAG, 0.985D);
        int ticks = Mth.clamp((int) Math.round(ticksRaw), 100, MAX_BALLISTIC_TICKS);
        return new BallisticProfile(drag, grav, vertDrag, ticks);
    }

    private static double lerpScaleSpeed(double s, double s1_5, double s10, double s50, double s100, double s500) {
        return lerpScaleValue(s, s1_5, s10, s50, s100, s500);
    }

    private static double lerpScaleValue(double s, double v1_5, double v10, double v50, double v100, double v500) {
        if (s <= 10.0D) {
            return Mth.lerp(Mth.clamp((s - 1.5D) / 8.5D, 0.0D, 1.0D), v1_5, v10);
        }
        if (s <= 50.0D) {
            return Mth.lerp((s - 10.0D) / 40.0D, v10, v50);
        }
        if (s <= 100.0D) {
            return Mth.lerp((s - 50.0D) / 50.0D, v50, v100);
        }
        return Mth.lerp(Mth.clamp((s - 100.0D) / 400.0D, 0.0D, 1.0D), v100, v500);
    }

    /**
     * 激活指定实体的低阻高空弹道飞行态（兼容旧调用方，采用默认参数）。
     */
    public static void activateBallisticFlight(Entity entity, int maxTicks, Vec3 initialVel) {
        int clampedTicks = Mth.clamp(maxTicks, 1, MAX_BALLISTIC_TICKS);
        activateBallisticFlight(entity, new BallisticProfile(
                BALLISTIC_HORIZ_DRAG, VANILLA_GRAVITY, VANILLA_VERT_DRAG, clampedTicks), initialVel);
    }

    /**
     * 激活指定实体的自适应低阻高空弹道飞行态（按实体所在端侧分别写入独立状态表）。
     */
    public static void activateBallisticFlight(Entity entity, BallisticProfile profile, Vec3 initialVel) {
        if (entity == null || profile == null || profile.ballisticTicks() <= 0) {
            return;
        }
        int clampedTicks = Mth.clamp(profile.ballisticTicks(), 1, MAX_BALLISTIC_TICKS);
        BallisticProfile safeProfile = new BallisticProfile(
                Mth.clamp(profile.horizDrag(), VANILLA_AIR_DRAG, 0.9995D),
                Mth.clamp(profile.effectiveGravity(), 0.005D, 0.12D),
                Mth.clamp(profile.vertDrag(), 0.96D, 0.995D),
                clampedTicks
        );
        Map<UUID, BallisticState> map = entity.level().isClientSide ? CLIENT_BALLISTIC : SERVER_BALLISTIC;
        map.put(entity.getUUID(), new BallisticState(safeProfile));
    }

    /**
     * 立即结束指定实体在当前端侧的低阻弹道飞行态。
     */
    public static void clearBallisticFlight(Entity entity) {
        if (entity == null) {
            return;
        }
        Map<UUID, BallisticState> map = entity.level().isClientSide ? CLIENT_BALLISTIC : SERVER_BALLISTIC;
        map.remove(entity.getUUID());
    }

    /**
     * 查询指定实体在当前端侧是否处于低阻弹道飞行态。
     */
    public static boolean isBallisticFlightActive(Entity entity) {
        if (entity == null) {
            return false;
        }
        Map<UUID, BallisticState> map = entity.level().isClientSide ? CLIENT_BALLISTIC : SERVER_BALLISTIC;
        return map.containsKey(entity.getUUID());
    }

    /**
     * 清理全部客户端弹道状态（客户端退出存档/断连时调用）。
     */
    public static void clearAllClientStates() {
        CLIENT_BALLISTIC.clear();
    }

    /**
     * 授予服务端温柔放下免摔护盾（在 {@link LivingFallEvent} 中直接拦截摔伤结算）。
     */
    public static void grantGentleFallShield(Entity entity, int maxTicks) {
        if (entity == null || entity.level().isClientSide || maxTicks <= 0) {
            return;
        }
        long expireMs = System.currentTimeMillis() + maxTicks * 50L + 250L;
        SERVER_GENTLE_FALL_SHIELD.put(entity.getUUID(), new FallShield(expireMs));
    }

    /**
     * 提前撤除服务端温柔放下免摔护盾（例如着地稳定或被重新抛出时）。
     */
    public static void clearGentleFallShield(Entity entity) {
        if (entity == null || entity.level().isClientSide) {
            return;
        }
        SERVER_GENTLE_FALL_SHIELD.remove(entity.getUUID());
    }

    /**
     * 服务端驱动被抛飞的非玩家生物低阻弹道阻力补偿（由抓取状态机按需调用，避免全图 LivingTick 开销）。
     */
    public static void tickNonPlayerBallistic(Entity entity) {
        if (entity == null || entity.level().isClientSide || entity instanceof Player) {
            return;
        }
        BallisticState state = SERVER_BALLISTIC.get(entity.getUUID());
        if (state == null) {
            return;
        }
        if (shouldStopBallistic(entity, state)) {
            SERVER_BALLISTIC.remove(entity.getUUID());
            return;
        }
        applyDragCompensation(entity, state);
        state.elapsedTicks++;
        state.remainingTicks--;
        if (state.remainingTicks <= 0) {
            SERVER_BALLISTIC.remove(entity.getUUID());
        }
    }

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        Player player = event.player;
        if (player == null) {
            return;
        }
        boolean isClient = player.level().isClientSide;
        Map<UUID, BallisticState> map = isClient ? CLIENT_BALLISTIC : SERVER_BALLISTIC;
        BallisticState state = map.get(player.getUUID());
        if (state == null) {
            return;
        }

        if (event.phase == TickEvent.Phase.START) {
            state.travelTicked = true;
            return;
        }

        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        if (shouldStopBallistic(player, state)) {
            map.remove(player.getUUID());
            return;
        }
        if (!state.travelTicked) {
            return;
        }
        state.travelTicked = false;

        // 客户端本地玩家执行权威阻力补偿；服务端不改写 ServerPlayer 速度以免与客户端发包对抗
        if (isClient && player.isLocalPlayer()) {
            applyDragCompensation(player, state);
        }
        state.elapsedTicks++;
        state.remainingTicks--;
        if (state.remainingTicks <= 0) {
            map.remove(player.getUUID());
        }
    }

    @SubscribeEvent
    public static void onLivingFall(LivingFallEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity == null || entity.level().isClientSide) {
            return;
        }
        UUID uuid = entity.getUUID();
        FallShield shield = SERVER_GENTLE_FALL_SHIELD.get(uuid);
        if (shield == null) {
            return;
        }
        if (System.currentTimeMillis() > shield.expireMs()) {
            SERVER_GENTLE_FALL_SHIELD.remove(uuid);
            return;
        }
        event.setCanceled(true);
        entity.fallDistance = 0.0F;
        entity.resetFallDistance();
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        UUID uuid = event.getEntity().getUUID();
        SERVER_BALLISTIC.remove(uuid);
        SERVER_GENTLE_FALL_SHIELD.remove(uuid);
    }

    @SubscribeEvent
    public static void onLivingDeath(LivingDeathEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity == null || entity.level().isClientSide) {
            return;
        }
        UUID uuid = entity.getUUID();
        SERVER_BALLISTIC.remove(uuid);
        SERVER_GENTLE_FALL_SHIELD.remove(uuid);
    }

    private static boolean shouldStopBallistic(Entity entity, BallisticState state) {
        if (entity.isRemoved() || !entity.isAlive() || state.remainingTicks <= 0) {
            return true;
        }
        if (entity.isInWater() || entity.isInLava()) {
            return true;
        }
        if (entity instanceof LivingEntity living && (living.onClimbable() || living.isFallFlying())) {
            return true;
        }
        if (entity instanceof Player player) {
            if (player.getAbilities().flying || player.isSpectator() || BodyClimbStateRegistry.isClimbing(player)) {
                return true;
            }
        }
        if (state.elapsedTicks >= 5 && entity.onGround()) {
            return true;
        }
        if (state.elapsedTicks >= 4 && entity.horizontalCollision) {
            return true;
        }
        return false;
    }

    private static void applyDragCompensation(Entity entity, BallisticState state) {
        Vec3 vel = entity.getDeltaMovement();
        BallisticProfile profile = state.profile;
        double hComp = profile.horizDrag() / VANILLA_AIR_DRAG;
        double nx = vel.x * hComp;
        double nz = vel.z * hComp;

        // 精确反推原版垂直积分前的 vy，并补偿为自适应重力与垂直阻力曲线；顶撞天花板时不篡改 vy
        double ny = vel.y;
        if (!entity.verticalCollision || entity.onGround()) {
            double preVanillaVy = (vel.y / VANILLA_VERT_DRAG) + VANILLA_GRAVITY;
            ny = (preVanillaVy - profile.effectiveGravity()) * profile.vertDrag();
        }

        double totalSpeed = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (totalSpeed > MAX_BALLISTIC_SPEED && totalSpeed > 1.0E-6D) {
            double k = MAX_BALLISTIC_SPEED / totalSpeed;
            nx *= k;
            ny *= k;
            nz *= k;
        }
        if (!Mth.equal(nx, vel.x) || !Mth.equal(ny, vel.y) || !Mth.equal(nz, vel.z)) {
            entity.setDeltaMovement(nx, ny, nz);
            if (!entity.level().isClientSide) {
                entity.hurtMarked = true;
            }
        }
    }
}
