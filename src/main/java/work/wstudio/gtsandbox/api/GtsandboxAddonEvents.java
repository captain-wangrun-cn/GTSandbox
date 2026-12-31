package work.wstudio.gtsandbox.api;

import net.minecraftforge.eventbus.api.Event;

import work.wstudio.gtsandbox.api.dialogue.GiantessDialogueSet;
import work.wstudio.gtsandbox.api.model.AddonModelDefinition;
import work.wstudio.gtsandbox.api.sound.GiantessSoundSet;

/**
 * GTSandbox 双端扩展包注册事件集（通过 {@code MinecraftForge.EVENT_BUS} 分发）。
 * <p>附属 Mod 可使用 {@code @Mod.EventBusSubscriber(modid = "your_addon")} 监听这些事件，
 * 注册扩展包元数据、角色模型定义、自定义音效集与台词/语音集。</p>
 */
public final class GtsandboxAddonEvents {

    private GtsandboxAddonEvents() {
    }

    /**
     * 扩展包元信息注册事件：所有需要参与双端校验与自动同步的附属 Mod 均应首先注册。
     */
    public static final class RegisterAddonsEvent extends Event {
        private final GtsandboxAddonRegistry registry;

        RegisterAddonsEvent(GtsandboxAddonRegistry registry) {
            this.registry = registry;
        }

        public void register(GtsandboxAddonMeta meta) {
            this.registry.registerAddonMeta(meta);
        }
    }

    /**
     * 角色模型元数据注册事件（双端安全；客户端渲染绑请监听 {@code GtsandboxClientAddonEvents}）。
     */
    public static final class RegisterModelsEvent extends Event {
        private final GtsandboxAddonRegistry registry;

        RegisterModelsEvent(GtsandboxAddonRegistry registry) {
            this.registry = registry;
        }

        public void register(AddonModelDefinition definition) {
            this.registry.registerModel(definition);
        }
    }

    /**
     * 巨大娘音效集注册事件。
     */
    public static final class RegisterSoundSetsEvent extends Event {
        private final GtsandboxAddonRegistry registry;

        RegisterSoundSetsEvent(GtsandboxAddonRegistry registry) {
            this.registry = registry;
        }

        public void register(GiantessSoundSet soundSet) {
            this.registry.registerSoundSet(soundSet);
        }
    }

    /**
     * 巨大娘台词与语音集注册事件。
     */
    public static final class RegisterDialogueSetsEvent extends Event {
        private final GtsandboxAddonRegistry registry;

        RegisterDialogueSetsEvent(GtsandboxAddonRegistry registry) {
            this.registry = registry;
        }

        public void register(GiantessDialogueSet dialogueSet) {
            this.registry.registerDialogueSet(dialogueSet);
        }
    }
}
