package work.wstudio.gtsandbox.api;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.eventbus.api.Event;

import work.wstudio.gtsandbox.api.dialogue.GiantessDialogueSet;
import work.wstudio.gtsandbox.api.model.AddonModelDefinition;
import work.wstudio.gtsandbox.api.sound.GiantessSoundSet;

/**
 * GTSandbox 双端扩展包注册与运行时事件集（通过 {@code MinecraftForge.EVENT_BUS} 分发）。
 * <p>附属 Mod 可使用 {@code @Mod.EventBusSubscriber(modid = "your_addon")} 监听这些事件，
 * 注册扩展包元数据、角色模型定义、自定义音效集、台词/语音集以及踩踏反馈逻辑。</p>
 */
public final class GtsandboxAddonEvents {

    private GtsandboxAddonEvents() {
    }

    /**
     * 巨大娘踩踏 / 拍砸命中类型，供扩展包区分不同动作场景。
     */
    public enum StompKind {
        /** 普通步行 / 慢跑 / 跨步奔跑落脚 */
        FOOTSTEP,
        /** 高空坠落重击砸地 */
        HEAVY_LANDING,
        /** 定点重踏 / 连续踩扁 */
        DIRECTED_STOMP,
        /** 俯身手掌拍砸 */
        PALM_SLAM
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

    /**
     * 巨大娘踩踏或掌拍成功命中存活实体后触发的服务端事件。
     * <p>供扩展包实现自定义血迹贴花、飞溅粒子、专属压扁/碎裂音效等扩展反馈。</p>
     */
    public static final class StompEntityEvent extends Event {
        private final ServerLevel level;
        private final LivingEntity giantess;
        private final LivingEntity target;
        private final StompKind kind;
        private final Vec3 impactPos;
        private final float giantessScale;
        private final float impactRadius;
        private final float damageDealt;
        private final boolean killed;
        private final boolean inWater;
        private final boolean strideRun;

        public StompEntityEvent(
                ServerLevel level,
                LivingEntity giantess,
                LivingEntity target,
                StompKind kind,
                Vec3 impactPos,
                float giantessScale,
                float impactRadius,
                float damageDealt,
                boolean killed,
                boolean inWater,
                boolean strideRun
        ) {
            this.level = level;
            this.giantess = giantess;
            this.target = target;
            this.kind = kind;
            this.impactPos = impactPos;
            this.giantessScale = giantessScale;
            this.impactRadius = impactRadius;
            this.damageDealt = damageDealt;
            this.killed = killed;
            this.inWater = inWater;
            this.strideRun = strideRun;
        }

        public ServerLevel getLevel() {
            return this.level;
        }

        public LivingEntity getGiantess() {
            return this.giantess;
        }

        public LivingEntity getTarget() {
            return this.target;
        }

        public StompKind getKind() {
            return this.kind;
        }

        public Vec3 getImpactPos() {
            return this.impactPos;
        }

        public float getGiantessScale() {
            return this.giantessScale;
        }

        public float getImpactRadius() {
            return this.impactRadius;
        }

        public float getDamageDealt() {
            return this.damageDealt;
        }

        public boolean isKilled() {
            return this.killed;
        }

        public boolean isInWater() {
            return this.inWater;
        }

        public boolean isStrideRun() {
            return this.strideRun;
        }
    }
}
