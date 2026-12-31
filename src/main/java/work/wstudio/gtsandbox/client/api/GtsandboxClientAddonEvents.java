package work.wstudio.gtsandbox.client.api;

import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.eventbus.ListenerList;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventListenerHelper;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.client.model.GiantessRenderProvider;
import work.wstudio.gtsandbox.client.model.SkeletonBoneMapper;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;

import java.util.Map;

/**
 * GTSandbox 客户端扩展包渲染注册事件（仅物理客户端派发）。
 */
public final class GtsandboxClientAddonEvents {

    private GtsandboxClientAddonEvents() {
    }

    /**
     * 简易模型资源绑定描述：附属 Mod 只需提供自身 {@code assets/<modid>/} 下的资源路径，
     * GTSandbox 会自动完成 Bedrock 几何规范化、四级骨骼映射与 3D OBB 烘焙。
     */
    public record ClientModelSpec(
            String modelId,
            ResourceLocation modelResource,
            ResourceLocation textureResource,
            @Nullable ResourceLocation animationResource,
            @Nullable String preferredIdleAnimation,
            Map<GiantessBoneSlot, String> boneOverrides,
            SkeletonBoneMapper.AlignmentOverride alignmentOverride
    ) {
        public ClientModelSpec(
                String modelId,
                ResourceLocation modelResource,
                ResourceLocation textureResource,
                @Nullable ResourceLocation animationResource
        ) {
            this(
                    modelId,
                    modelResource,
                    textureResource,
                    animationResource,
                    null,
                    Map.of(),
                    SkeletonBoneMapper.AlignmentOverride.DEFAULT
            );
        }
    }

    /**
     * 简易模式：注册基于标准 {@link ResourceLocation} 的 GeckoLib 模型规格。
     */
    public static final class RegisterClientModelSpecsEvent extends Event {
        private static final ListenerList LISTENERS =
                new ListenerList(EventListenerHelper.getListenerList(Event.class));

        @Nullable
        private final AddonModelRenderProvider provider;

        /** 供 Forge EventBus 构造监听器列表使用。 */
        public RegisterClientModelSpecsEvent() {
            this(null);
        }

        RegisterClientModelSpecsEvent(@Nullable AddonModelRenderProvider provider) {
            this.provider = provider;
        }

        public void register(ClientModelSpec spec) {
            if (this.provider != null) {
                this.provider.registerSpec(spec);
            }
        }

        @Override
        public ListenerList getListenerList() {
            return LISTENERS;
        }
    }

    /**
     * 高级模式：注册自定义 {@link GiantessRenderProvider} 渲染后端。
     */
    public static final class RegisterClientModelRenderersEvent extends Event {
        private static final ListenerList LISTENERS =
                new ListenerList(EventListenerHelper.getListenerList(Event.class));

        @Nullable
        private final GiantessRenderRegistry registry;

        /** 供 Forge EventBus 构造监听器列表使用。 */
        public RegisterClientModelRenderersEvent() {
            this(null);
        }

        RegisterClientModelRenderersEvent(@Nullable GiantessRenderRegistry registry) {
            this.registry = registry;
        }

        public void register(GiantessRenderProvider provider) {
            if (this.registry != null) {
                this.registry.registerCustomProvider(provider);
            }
        }

        @Override
        public ListenerList getListenerList() {
            return LISTENERS;
        }
    }
}
