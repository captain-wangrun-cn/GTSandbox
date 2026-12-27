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
                    // 默认按 10 倍缩放，运行时由 GiantessDummyEntity.getDimensions 动态随 scale 缩放
                    .sized(3.6F, 20.0F)
                    // 追踪距离 64 区块 (1024 格)，彻底防止超巨型体型在远景视距内消失
                    .clientTrackingRange(64)
                    // 每 tick（20Hz）全频同步位置与状态，彻底消除 10Hz 同步阶梯感
                    .updateInterval(1)
                    .build("giantess_dummy"));

    public static void register(IEventBus eventBus) {
        ENTITY_TYPES.register(eventBus);
    }

    @SubscribeEvent
    public static void onRegisterAttributes(EntityAttributeCreationEvent event) {
        event.put(GIANTESS_DUMMY.get(), GiantessDummyEntity.createAttributes().build());
    }
}
