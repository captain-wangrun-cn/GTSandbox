package work.wstudio.gtsandbox;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import org.slf4j.Logger;

import work.wstudio.gtsandbox.api.GtsandboxAddonRegistry;
import work.wstudio.gtsandbox.client.api.GiantessRenderRegistry;
import work.wstudio.gtsandbox.client.renderer.GiantessDummyRenderer;
import work.wstudio.gtsandbox.item.GiantessControllerItem;
import work.wstudio.gtsandbox.item.GiantessSpawnEggItem;
import work.wstudio.gtsandbox.item.SurvivalControllerItem;
import work.wstudio.gtsandbox.modelpack.ModelPackRegistry;
import work.wstudio.gtsandbox.network.ModNetwork;
import work.wstudio.gtsandbox.registry.ModEntities;

/**
 * GTSandbox 模组主入口：负责注册方块、物品、实体、创造栏、网络通道与配置。
 */
@Mod(Gtsandbox.MODID)
public class Gtsandbox {

    // 模组 ID（需与 META-INF/mods.toml 中的配置保持一致）
    public static final String MODID = "gtsandbox";
    // 统一 SLF4J 日志记录器
    private static final Logger LOGGER = LogUtils.getLogger();

    // 延迟注册器（命名空间统一为 gtsandbox）
    public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, MODID);
    public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, MODID);
    public static final DeferredRegister<CreativeModeTab> CREATIVE_MODE_TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MODID);

    // 示例方块及其对应物品（gtsandbox:example_block）
    public static final RegistryObject<Block> EXAMPLE_BLOCK = BLOCKS.register(
            "example_block",
            () -> new Block(BlockBehaviour.Properties.of().mapColor(MapColor.STONE))
    );
    public static final RegistryObject<Item> EXAMPLE_BLOCK_ITEM = ITEMS.register(
            "example_block",
            () -> new BlockItem(EXAMPLE_BLOCK.get(), new Item.Properties())
    );

    // 示例食物物品（gtsandbox:example_item）
    public static final RegistryObject<Item> EXAMPLE_ITEM = ITEMS.register(
            "example_item",
            () -> new Item(new Item.Properties().food(
                    new FoodProperties.Builder().alwaysEat().nutrition(1).saturationMod(2f).build()
            ))
    );

    // 第一阶段巨大娘白模刷怪蛋（自动记录放置者为实体主人）
    public static final RegistryObject<Item> GIANTESS_DUMMY_SPAWN_EGG = ITEMS.register(
            "giantess_dummy_spawn_egg",
            () -> new GiantessSpawnEggItem(ModEntities.GIANTESS_DUMMY, 0xF3E5D8, 0x6366F1, new Item.Properties())
    );

    // 巨大娘创造控制终端：全功能调试、传送、缩放、模型与全局规则管理
    public static final RegistryObject<Item> GIANTESS_CONTROLLER = ITEMS.register(
            "giantess_controller",
            () -> new GiantessControllerItem(new Item.Properties().stacksTo(1))
    );

    // 契约控制器（生存版）：仅控已认领伙伴，开放日常陪伴互动，禁止传送/缩放/改模/删除/规则修改
    public static final RegistryObject<Item> SURVIVAL_CONTROLLER = ITEMS.register(
            "survival_controller",
            () -> new SurvivalControllerItem(new Item.Properties().stacksTo(1))
    );

    // 模组创造模式物品栏（位于战斗栏之后）
    public static final RegistryObject<CreativeModeTab> EXAMPLE_TAB = CREATIVE_MODE_TABS.register(
            "example_tab",
            () -> CreativeModeTab.builder()
                    .withTabsBefore(CreativeModeTabs.COMBAT)
                    .icon(() -> GIANTESS_CONTROLLER.get().getDefaultInstance())
                    .displayItems((parameters, output) -> {
                        output.accept(GIANTESS_CONTROLLER.get());
                        output.accept(SURVIVAL_CONTROLLER.get());
                        output.accept(GIANTESS_DUMMY_SPAWN_EGG.get());
                        output.accept(EXAMPLE_ITEM.get());
                    })
                    .build()
    );

    public Gtsandbox() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();

        // 1. 注册通用初始化监听
        modEventBus.addListener(this::commonSetup);

        // 2. 将各类延迟注册器挂载到 Mod 事件总线
        BLOCKS.register(modEventBus);
        ITEMS.register(modEventBus);
        ModEntities.register(modEventBus);
        CREATIVE_MODE_TABS.register(modEventBus);

        // 3. 注册服务端/游戏内事件监听
        MinecraftForge.EVENT_BUS.register(this);

        // 4. 向原版创造栏追加模组物品
        modEventBus.addListener(this::addCreative);

        // 5. 注册 Forge 通用配置文件（ForgeConfigSpec）
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, Config.SPEC);
    }

    private void commonSetup(final FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            ModNetwork.register();
            ModelPackRegistry.getInstance().reload();
            GtsandboxAddonRegistry.getInstance().bootstrap();
        });
        LOGGER.info("[GTSandbox] 通用初始化完成，网络通道、模型包与扩展包系统已注册");
    }

    private void addCreative(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.BUILDING_BLOCKS) {
            event.accept(EXAMPLE_BLOCK_ITEM);
        }
        if (event.getTabKey() == CreativeModeTabs.SPAWN_EGGS) {
            event.accept(GIANTESS_DUMMY_SPAWN_EGG);
        }
        if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
            event.accept(GIANTESS_CONTROLLER);
            event.accept(SURVIVAL_CONTROLLER);
        }
    }

    @SubscribeEvent
    public void onServerStarting(ServerStartingEvent event) {
        LOGGER.info("[GTSandbox] 服务端启动中");
    }

    /**
     * 客户端专属 Mod 事件订阅（仅在物理客户端加载，避免服务端引用 client 类）。
     */
    @Mod.EventBusSubscriber(modid = MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static class ClientModEvents {

        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            event.enqueueWork(() -> GiantessRenderRegistry.getInstance().dispatchClientRegistrationEvents());
            LOGGER.info("[GTSandbox] 客户端初始化完成");
            LOGGER.info("[GTSandbox] 当前玩家名 >> {}", Minecraft.getInstance().getUser().getName());
        }

        @SubscribeEvent
        public static void onRegisterClientReloadListeners(RegisterClientReloadListenersEvent event) {
            event.registerReloadListener(GiantessRenderRegistry.getInstance());
        }

        @SubscribeEvent
        public static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
            event.registerEntityRenderer(ModEntities.GIANTESS_DUMMY.get(), GiantessDummyRenderer::new);
        }
    }
}
