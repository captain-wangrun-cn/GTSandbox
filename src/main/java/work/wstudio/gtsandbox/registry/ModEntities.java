package work.wstudio.gtsandbox.registry;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import work.wstudio.gtsandbox.Gtsandbox;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;

@Mod.EventBusSubscriber(modid = Gtsandbox.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public class ModEntities {

    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, Gtsandbox.MODID);

    public static final RegistryObject<EntityType<GiantessDummyEntity>> GIANTESS_DUMMY =
            ENTITY_TYPES.register("giantess_dummy", () -> EntityType.Builder
                    .of(GiantessDummyEntity::new, MobCategory.CREATURE)
                    // 默认按 10 倍缩放 (原版宽 ~0.6, 高 ~2.0 -> 宽 ~3.6, 高 ~20.0)
                    .sized(3.6F, 20.0F)
                    // 追踪距离 16 区块 (256 格)，防止稍远就消失
                    .clientTrackingRange(16)
                    .updateInterval(2)
                    .build("giantess_dummy"));

    public static void register(IEventBus eventBus) {
        ENTITY_TYPES.register(eventBus);
    }

    @SubscribeEvent
    public static void onRegisterAttributes(EntityAttributeCreationEvent event) {
        event.put(GIANTESS_DUMMY.get(), GiantessDummyEntity.createAttributes().build());
    }
}
