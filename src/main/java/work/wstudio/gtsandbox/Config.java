package work.wstudio.gtsandbox;

import net.minecraft.util.Mth;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.config.ModConfigEvent;

import work.wstudio.gtsandbox.client.fx.GiantessCameraShakeHandler;
import work.wstudio.gtsandbox.entity.FootstepSafetyAvoidance;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessVisionSystem;
import work.wstudio.gtsandbox.world.GiantessDestructionEngine;
import work.wstudio.gtsandbox.world.GiantessStompFeedback;
import work.wstudio.gtsandbox.world.StompDamageRules;

/**
 * GTSandbox 通用配置（震动、粒子、自然压痕、重踏破坏与建筑保护开关）。
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public class Config {
    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();

    private static final ForgeConfigSpec.BooleanValue ENABLE_CAMERA_SHAKE = BUILDER
            .comment("Enable low-frequency camera shake on nearby giantess footsteps")
            .define("enableCameraShake", true);

    private static final ForgeConfigSpec.DoubleValue CAMERA_SHAKE_INTENSITY = BUILDER
            .comment("Camera shake intensity multiplier on nearby giantess footsteps (0.0 = off, 1.5 = default, max 3.0)")
            .defineInRange("cameraShakeIntensity", 1.5D, 0.0D, 3.0D);

    private static final ForgeConfigSpec.BooleanValue ENABLE_STOMP_PARTICLES = BUILDER
            .comment("Enable stomp dust and water splash shockwave particles")
            .define("enableStompParticles", true);

    private static final ForgeConfigSpec.BooleanValue ENABLE_FOLIAGE_TRAMPLE = BUILDER
            .comment("Enable soft wild foliage/snow imprints under giant footsteps (never harms buildings or crops)")
            .define("enableFoliageTrample", true);

    private static final ForgeConfigSpec.BooleanValue ENABLE_HEAVY_DESTRUCTION = BUILDER
            .comment("Enable optional heavy natural terrain depression on massive stomps/sprints (default false)")
            .define("enableHeavyDestruction", false);

    private static final ForgeConfigSpec.BooleanValue PROTECT_BUILDINGS = BUILDER
            .comment("Strictly protect man-made building blocks and villages even when heavy destruction is enabled")
            .define("protectBuildings", true);

    private static final ForgeConfigSpec.BooleanValue ENABLE_THROW_FALL_DAMAGE = BUILDER
            .comment("Enable fall damage when thrown by a giantess into the predicted landing zone")
            .define("enableThrowFallDamage", true);

    private static final ForgeConfigSpec.BooleanValue ENABLE_STOMP_DAMAGE = BUILDER
            .comment("Master switch for giantess foot stomp damage")
            .define("enableStompDamage", true);

    private static final ForgeConfigSpec.BooleanValue STOMP_DAMAGE_OWNER = BUILDER
            .comment("Whether giantess footsteps can damage her owner player")
            .define("stompDamageOwner", false);

    private static final ForgeConfigSpec.BooleanValue STOMP_DAMAGE_FRIENDLY = BUILDER
            .comment("Whether giantess footsteps can damage friendly mobs (villagers, animals, pets, etc.)")
            .define("stompDamageFriendly", false);

    private static final ForgeConfigSpec.BooleanValue STOMP_DAMAGE_NEUTRAL = BUILDER
            .comment("Whether giantess footsteps can damage neutral mobs (wolves, bees, iron golems, endermen, etc.)")
            .define("stompDamageNeutral", false);

    private static final ForgeConfigSpec.BooleanValue STOMP_DAMAGE_HOSTILE = BUILDER
            .comment("Whether giantess footsteps can damage hostile monsters")
            .define("stompDamageHostile", true);

    private static final ForgeConfigSpec.BooleanValue STOMP_DAMAGE_OTHER_PLAYERS = BUILDER
            .comment("Whether giantess footsteps can damage players other than her owner")
            .define("stompDamageOtherPlayers", false);

    private static final ForgeConfigSpec.DoubleValue STOMP_DAMAGE_MULTIPLIER = BUILDER
            .comment("Global multiplier for giantess foot stomp damage (0.0 = off, 1.0 = default, max 5.0)")
            .defineInRange("stompDamageMultiplier", 1.0D, 0.0D, 5.0D);

    private static final ForgeConfigSpec.IntValue DESTRUCTION_LEVEL = BUILDER
            .comment("Staged terrain destruction level: 0=OFF, 1=SOFT(default), 2=FOOTPRINT, 3=COLLAPSE, 4=CATACLYSM")
            .defineInRange("destructionLevel", GiantessDestructionEngine.DestructionLevel.SOFT.getLevel(), 0, 4);

    private static final ForgeConfigSpec.IntValue DESTRUCTION_MAX_BLOCKS_PER_TICK = BUILDER
            .comment("Maximum number of blocks modified per tick per dimension by the destruction queue (40-1200)")
            .defineInRange("destructionMaxBlocksPerTick",
                    GiantessDestructionEngine.DEFAULT_BLOCKS_PER_TICK,
                    GiantessDestructionEngine.MIN_BLOCKS_PER_TICK,
                    GiantessDestructionEngine.MAX_BLOCKS_PER_TICK);

    private static final ForgeConfigSpec.BooleanValue ENABLE_DEBRIS_ENTITIES = BUILDER
            .comment("Enable capped falling-block debris splash during collapse/cataclysm stomps")
            .define("enableDebrisEntities", true);

    private static final ForgeConfigSpec.BooleanValue ENABLE_FULL_BODY_DESTRUCTION = BUILDER
            .comment("Enable full-body OBB sweep, posture settle, climb grip, and heavy landing destruction")
            .define("enableFullBodyDestruction", true);

    private static final ForgeConfigSpec.BooleanValue DIRECTED_STOMP_FOLLOW_GLOBAL = BUILDER
            .comment("Whether directed stomp/crush/palm-slam follows global destructionLevel & protectBuildings (false = force strong demolition)")
            .define("directedStompFollowGlobal", false);

    private static final ForgeConfigSpec.BooleanValue ENABLE_VISION_SYSTEM = BUILDER
            .comment("Enable true head-bone frustum vision & LOS awareness (replaces global radar LookAt)")
            .define("enableVisionSystem", true);

    private static final ForgeConfigSpec.IntValue FOOTSTEP_AVOIDANCE_MODE = BUILDER
            .comment("Footstep entity avoidance mode: 0=CAUTIOUS(default), 1=ALLY_ONLY, 2=UNCONSCIOUS")
            .defineInRange("footstepAvoidanceMode", FootstepSafetyAvoidance.AvoidanceMode.CAUTIOUS.getId(), 0, 2);

    private static final ForgeConfigSpec.BooleanValue ALLOW_ADDON_DOWNLOAD = BUILDER
            .comment("Allow clients to download missing or outdated server addons via /gtaddons sync")
            .define("allowAddonDownload", true);

    private static final ForgeConfigSpec.IntValue MAX_ADDON_DOWNLOAD_SIZE_MB = BUILDER
            .comment("Maximum single addon jar size (MB) allowed for /gtaddons sync streaming")
            .defineInRange("maxAddonDownloadSizeMb", 64, 1, 512);

    private static final ForgeConfigSpec.BooleanValue STRICT_ADDON_MISMATCH_KICK = BUILDER
            .comment("Disconnect clients whose addons do not match the server manifest (default false = warn only)")
            .define("strictAddonMismatchKick", false);

    static final ForgeConfigSpec SPEC = BUILDER.build();

    @SubscribeEvent
    static void onLoad(final ModConfigEvent event) {
        GiantessStompFeedback.enableCameraShake = ENABLE_CAMERA_SHAKE.get();
        GiantessStompFeedback.enableParticles = ENABLE_STOMP_PARTICLES.get();
        GiantessStompFeedback.enableFoliageTrample = ENABLE_FOLIAGE_TRAMPLE.get();
        GiantessStompFeedback.enableHeavyDestruction = ENABLE_HEAVY_DESTRUCTION.get();
        GiantessStompFeedback.protectBuildings = PROTECT_BUILDINGS.get();
        GiantessDummyEntity.enableThrowFallDamage = ENABLE_THROW_FALL_DAMAGE.get();

        // 同步分级分帧破坏引擎（兼容旧 enableHeavyDestruction 标志）
        GiantessDestructionEngine.DestructionLevel configuredLevel =
                GiantessDestructionEngine.DestructionLevel.byLevel(DESTRUCTION_LEVEL.get());
        if (GiantessStompFeedback.enableHeavyDestruction
                && !configuredLevel.isAtLeast(GiantessDestructionEngine.DestructionLevel.FOOTPRINT)) {
            configuredLevel = GiantessDestructionEngine.DestructionLevel.FOOTPRINT;
        }
        GiantessDestructionEngine.setDestructionLevel(configuredLevel);
        GiantessDestructionEngine.setMaxBlocksPerTick(DESTRUCTION_MAX_BLOCKS_PER_TICK.get());
        GiantessDestructionEngine.enableDebrisEntities = ENABLE_DEBRIS_ENTITIES.get();
        GiantessDestructionEngine.enableFullBodyDestruction = ENABLE_FULL_BODY_DESTRUCTION.get();
        GiantessDestructionEngine.directedStompFollowGlobal = DIRECTED_STOMP_FOLLOW_GLOBAL.get();

        // 同步真实视觉与落脚点避让默认模式
        GiantessVisionSystem.enabled = ENABLE_VISION_SYSTEM.get();
        FootstepSafetyAvoidance.globalMode = FootstepSafetyAvoidance.AvoidanceMode.byId(FOOTSTEP_AVOIDANCE_MODE.get());

        StompDamageRules.enableStompDamage = ENABLE_STOMP_DAMAGE.get();
        StompDamageRules.damageOwner = STOMP_DAMAGE_OWNER.get();
        StompDamageRules.damageFriendly = STOMP_DAMAGE_FRIENDLY.get();
        StompDamageRules.damageNeutral = STOMP_DAMAGE_NEUTRAL.get();
        StompDamageRules.damageHostile = STOMP_DAMAGE_HOSTILE.get();
        StompDamageRules.damageOtherPlayers = STOMP_DAMAGE_OTHER_PLAYERS.get();
        StompDamageRules.damageMultiplier = Mth.clamp(
                STOMP_DAMAGE_MULTIPLIER.get().floatValue(),
                StompDamageRules.MIN_DAMAGE_MULTIPLIER,
                StompDamageRules.MAX_DAMAGE_MULTIPLIER
        );

        float shakeIntensity = CAMERA_SHAKE_INTENSITY.get().floatValue();
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> GiantessCameraShakeHandler.globalMultiplier = shakeIntensity);
    }

    /**
     * 更新并持久化脚步镜头微震开关。
     */
    public static void setCameraShakeEnabled(boolean enabled) {
        GiantessStompFeedback.enableCameraShake = enabled;
        saveBoolean(ENABLE_CAMERA_SHAKE, enabled);
    }

    /**
     * 更新并持久化踩踏尘土/水花粒子开关。
     */
    public static void setStompParticlesEnabled(boolean enabled) {
        GiantessStompFeedback.enableParticles = enabled;
        saveBoolean(ENABLE_STOMP_PARTICLES, enabled);
    }

    /**
     * 更新并持久化草花/雪层自然压痕开关（同步分级破坏引擎）。
     */
    public static void setFoliageTrampleEnabled(boolean enabled) {
        GiantessStompFeedback.enableFoliageTrample = enabled;
        saveBoolean(ENABLE_FOLIAGE_TRAMPLE, enabled);
        if (!enabled && GiantessDestructionEngine.destructionLevel == GiantessDestructionEngine.DestructionLevel.SOFT) {
            setDestructionLevel(GiantessDestructionEngine.DestructionLevel.OFF);
        } else if (enabled && GiantessDestructionEngine.destructionLevel == GiantessDestructionEngine.DestructionLevel.OFF) {
            setDestructionLevel(GiantessDestructionEngine.DestructionLevel.SOFT);
        }
    }

    /**
     * 更新并持久化重踏地形压陷破坏开关（同步分级破坏引擎）。
     */
    public static void setHeavyDestructionEnabled(boolean enabled) {
        GiantessStompFeedback.enableHeavyDestruction = enabled;
        saveBoolean(ENABLE_HEAVY_DESTRUCTION, enabled);
        if (enabled && !GiantessDestructionEngine.destructionLevel.isAtLeast(
                GiantessDestructionEngine.DestructionLevel.FOOTPRINT)) {
            setDestructionLevel(GiantessDestructionEngine.DestructionLevel.FOOTPRINT);
        } else if (!enabled && GiantessDestructionEngine.destructionLevel.isAtLeast(
                GiantessDestructionEngine.DestructionLevel.FOOTPRINT)) {
            setDestructionLevel(GiantessStompFeedback.enableFoliageTrample
                    ? GiantessDestructionEngine.DestructionLevel.SOFT
                    : GiantessDestructionEngine.DestructionLevel.OFF);
        }
    }

    /**
     * 更新并持久化分级分帧地形破坏等级（0=OFF, 1=SOFT, 2=FOOTPRINT, 3=COLLAPSE, 4=CATACLYSM）。
     */
    public static void setDestructionLevel(GiantessDestructionEngine.DestructionLevel level) {
        GiantessDestructionEngine.DestructionLevel resolved =
                level != null ? level : GiantessDestructionEngine.DestructionLevel.SOFT;
        GiantessDestructionEngine.setDestructionLevel(resolved);
        saveInt(DESTRUCTION_LEVEL, resolved.getLevel());
        saveBoolean(ENABLE_FOLIAGE_TRAMPLE, GiantessStompFeedback.enableFoliageTrample);
        saveBoolean(ENABLE_HEAVY_DESTRUCTION, GiantessStompFeedback.enableHeavyDestruction);
    }

    /**
     * 更新并持久化分帧破坏队列每 tick 最大方块修改预算。
     */
    public static void setDestructionMaxBlocksPerTick(int budget) {
        GiantessDestructionEngine.setMaxBlocksPerTick(budget);
        saveInt(DESTRUCTION_MAX_BLOCKS_PER_TICK, GiantessDestructionEngine.maxBlocksPerTick);
    }

    /**
     * 更新并持久化崩塌飞溅碎块实体开关。
     */
    public static void setDebrisEntitiesEnabled(boolean enabled) {
        GiantessDestructionEngine.enableDebrisEntities = enabled;
        saveBoolean(ENABLE_DEBRIS_ENTITIES, enabled);
    }

    /**
     * 更新并持久化全身破坏扩展开关（全身 OBB 扫掠、姿态压痕、攀爬抓岩与高空重坠）。
     */
    public static void setFullBodyDestructionEnabled(boolean enabled) {
        GiantessDestructionEngine.enableFullBodyDestruction = enabled;
        saveBoolean(ENABLE_FULL_BODY_DESTRUCTION, enabled);
    }

    /**
     * 更新并持久化定点踩踏/掌拍是否沿用全局破坏设置开关。
     */
    public static void setDirectedStompFollowGlobal(boolean followGlobal) {
        GiantessDestructionEngine.directedStompFollowGlobal = followGlobal;
        saveBoolean(DIRECTED_STOMP_FOLLOW_GLOBAL, followGlobal);
    }

    /**
     * 更新并持久化真实头骨视锥视觉系统开关。
     */
    public static void setVisionSystemEnabled(boolean enabled) {
        GiantessVisionSystem.enabled = enabled;
        saveBoolean(ENABLE_VISION_SYSTEM, enabled);
    }

    /**
     * 更新并持久化落脚点实体避让全局模式。
     */
    public static void setFootstepAvoidanceMode(FootstepSafetyAvoidance.AvoidanceMode mode) {
        FootstepSafetyAvoidance.AvoidanceMode resolved =
                mode != null ? mode : FootstepSafetyAvoidance.AvoidanceMode.CAUTIOUS;
        FootstepSafetyAvoidance.globalMode = resolved;
        saveInt(FOOTSTEP_AVOIDANCE_MODE, resolved.getId());
    }

    /**
     * 更新并持久化人工建筑严格保护开关。
     */
    public static void setProtectBuildings(boolean enabled) {
        GiantessStompFeedback.protectBuildings = enabled;
        saveBoolean(PROTECT_BUILDINGS, enabled);
    }

    /**
     * 更新并持久化投掷摔落伤害开关。
     */
    public static void setThrowFallDamage(boolean enabled) {
        GiantessDummyEntity.enableThrowFallDamage = enabled;
        saveBoolean(ENABLE_THROW_FALL_DAMAGE, enabled);
    }

    /**
     * 更新并持久化踩踏伤害总开关。
     */
    public static void setStompDamageEnabled(boolean enabled) {
        StompDamageRules.enableStompDamage = enabled;
        saveBoolean(ENABLE_STOMP_DAMAGE, enabled);
    }

    /**
     * 更新并持久化指定目标分类的踩踏伤害开关。
     */
    public static void setStompDamageCategory(StompDamageRules.Category category, boolean enabled) {
        StompDamageRules.setCategoryEnabled(category, enabled);
        ForgeConfigSpec.BooleanValue entry = switch (category) {
            case OWNER -> STOMP_DAMAGE_OWNER;
            case FRIENDLY -> STOMP_DAMAGE_FRIENDLY;
            case NEUTRAL -> STOMP_DAMAGE_NEUTRAL;
            case HOSTILE -> STOMP_DAMAGE_HOSTILE;
            case OTHER_PLAYER -> STOMP_DAMAGE_OTHER_PLAYERS;
        };
        saveBoolean(entry, enabled);
    }

    /**
     * 读取当前配置的踩踏伤害倍率（若配置尚未加载则返回默认值 1.0）。
     */
    public static float getStompDamageMultiplier() {
        if (SPEC.isLoaded()) {
            return Mth.clamp(
                    STOMP_DAMAGE_MULTIPLIER.get().floatValue(),
                    StompDamageRules.MIN_DAMAGE_MULTIPLIER,
                    StompDamageRules.MAX_DAMAGE_MULTIPLIER
            );
        }
        return StompDamageRules.DEFAULT_DAMAGE_MULTIPLIER;
    }

    /**
     * 更新并持久化踩踏伤害倍率。
     */
    public static void setStompDamageMultiplier(float multiplier) {
        float clamped = Mth.clamp(
                multiplier,
                StompDamageRules.MIN_DAMAGE_MULTIPLIER,
                StompDamageRules.MAX_DAMAGE_MULTIPLIER
        );
        float rounded = Math.round(clamped * 100.0F) / 100.0F;
        StompDamageRules.damageMultiplier = rounded;
        if (SPEC.isLoaded()) {
            STOMP_DAMAGE_MULTIPLIER.set((double) rounded);
            SPEC.save();
        }
    }

    private static void saveBoolean(ForgeConfigSpec.BooleanValue entry, boolean value) {
        if (SPEC.isLoaded()) {
            entry.set(value);
            SPEC.save();
        }
    }

    private static void saveInt(ForgeConfigSpec.IntValue entry, int value) {
        if (SPEC.isLoaded()) {
            entry.set(value);
            SPEC.save();
        }
    }

    /**
     * 读取当前配置的镜头晃动强度倍率（若配置尚未加载则返回默认值 1.5）。
     */
    public static float getCameraShakeIntensity() {
        if (SPEC.isLoaded()) {
            return Mth.clamp(CAMERA_SHAKE_INTENSITY.get().floatValue(), 0.0F, 3.0F);
        }
        return 1.5F;
    }

    /**
     * 更新并持久化镜头晃动强度倍率（仅在客户端同步震动处理器）。
     */
    public static void setCameraShakeIntensity(float intensity) {
        float clamped = Mth.clamp(intensity, 0.0F, 3.0F);
        float rounded = Math.round(clamped * 100.0F) / 100.0F;
        if (SPEC.isLoaded()) {
            CAMERA_SHAKE_INTENSITY.set((double) rounded);
            SPEC.save();
        }
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> GiantessCameraShakeHandler.globalMultiplier = rounded);
    }

    /**
     * 是否允许客户端通过 {@code /gtaddons sync} 从服务端分块下载扩展包 JAR。
     */
    public static boolean isAllowAddonDownload() {
        return !SPEC.isLoaded() || ALLOW_ADDON_DOWNLOAD.get();
    }

    /**
     * 允许服务端分块下发的单个扩展包 JAR 上限（MB）。
     */
    public static int getMaxAddonDownloadSizeMb() {
        return SPEC.isLoaded() ? MAX_ADDON_DOWNLOAD_SIZE_MB.get() : 64;
    }

    /**
     * 扩展包校验存在缺失或版本不符时是否强制断开客户端连接。
     */
    public static boolean isStrictAddonMismatchKick() {
        return SPEC.isLoaded() && STRICT_ADDON_MISMATCH_KICK.get();
    }
}
