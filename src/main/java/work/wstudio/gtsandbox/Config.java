package work.wstudio.gtsandbox;

import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.config.ModConfigEvent;

import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.world.GiantessStompFeedback;

/**
 * GTSandbox 通用配置（震动、粒子、自然压痕、重踏破坏与建筑保护开关）。
 */
@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public class Config {
    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();

    private static final ForgeConfigSpec.BooleanValue ENABLE_CAMERA_SHAKE = BUILDER
            .comment("Enable low-frequency camera shake on nearby giantess footsteps")
            .define("enableCameraShake", true);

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

    static final ForgeConfigSpec SPEC = BUILDER.build();

    @SubscribeEvent
    static void onLoad(final ModConfigEvent event) {
        GiantessStompFeedback.enableCameraShake = ENABLE_CAMERA_SHAKE.get();
        GiantessStompFeedback.enableParticles = ENABLE_STOMP_PARTICLES.get();
        GiantessStompFeedback.enableFoliageTrample = ENABLE_FOLIAGE_TRAMPLE.get();
        GiantessStompFeedback.enableHeavyDestruction = ENABLE_HEAVY_DESTRUCTION.get();
        GiantessStompFeedback.protectBuildings = PROTECT_BUILDINGS.get();
        GiantessDummyEntity.enableThrowFallDamage = ENABLE_THROW_FALL_DAMAGE.get();
    }
}
