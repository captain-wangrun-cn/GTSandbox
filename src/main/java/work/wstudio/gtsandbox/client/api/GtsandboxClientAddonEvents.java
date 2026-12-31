package work.wstudio.gtsandbox.client.api;

import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.eventbus.api.Event;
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
        private final AddonModelRenderProvider provider;

        RegisterClientModelSpecsEvent(AddonModelRenderProvider provider) {
            this.provider = provider;
        }

        public void register(ClientModelSpec spec) {
            this.provider.registerSpec(spec);
        }
    }

    /**
     * 高级模式：注册自定义 {@link GiantessRenderProvider} 渲染后端。
     */
    public static final class RegisterClientModelRenderersEvent extends Event {
        private final GiantessRenderRegistry registry;

        RegisterClientModelRenderersEvent(GiantessRenderRegistry registry) {
            this.registry = registry;
        }

        public void register(GiantessRenderProvider provider) {
            this.registry.registerCustomProvider(provider);
        }
    }
}
