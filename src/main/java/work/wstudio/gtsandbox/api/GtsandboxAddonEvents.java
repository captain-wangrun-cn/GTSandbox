package work.wstudio.gtsandbox.api;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.eventbus.ListenerList;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventListenerHelper;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.api.dialogue.GiantessDialogueSet;
import work.wstudio.gtsandbox.api.model.AddonModelDefinition;
import work.wstudio.gtsandbox.api.sound.GiantessSoundSet;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessVisionSystem;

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
     * 扩展包元信息注册事件：所有需要参与双端校验的附属 Mod 均应首先注册。
     */
    public static final class RegisterAddonsEvent extends Event {
        private static final ListenerList LISTENERS =
                new ListenerList(EventListenerHelper.getListenerList(Event.class));

        @Nullable
        private final GtsandboxAddonRegistry registry;

        /** 供 Forge EventBus 构造监听器列表使用。 */
        public RegisterAddonsEvent() {
            this(null);
        }

        RegisterAddonsEvent(@Nullable GtsandboxAddonRegistry registry) {
            this.registry = registry;
        }

        public void register(GtsandboxAddonMeta meta) {
            if (this.registry != null) {
                this.registry.registerAddonMeta(meta);
            }
        }

        @Override
        public ListenerList getListenerList() {
            return LISTENERS;
        }
    }

    /**
     * 角色模型元数据注册事件（双端安全；客户端渲染绑定请监听 {@code GtsandboxClientAddonEvents}）。
     */
    public static final class RegisterModelsEvent extends Event {
        private static final ListenerList LISTENERS =
                new ListenerList(EventListenerHelper.getListenerList(Event.class));

        @Nullable
        private final GtsandboxAddonRegistry registry;

        /** 供 Forge EventBus 构造监听器列表使用。 */
        public RegisterModelsEvent() {
            this(null);
        }

        RegisterModelsEvent(@Nullable GtsandboxAddonRegistry registry) {
            this.registry = registry;
        }

        public void register(AddonModelDefinition definition) {
            if (this.registry != null) {
                this.registry.registerModel(definition);
            }
        }

        @Override
        public ListenerList getListenerList() {
            return LISTENERS;
        }
    }

    /**
     * 巨大娘音效集注册事件。
     */
    public static final class RegisterSoundSetsEvent extends Event {
        private static final ListenerList LISTENERS =
                new ListenerList(EventListenerHelper.getListenerList(Event.class));

        @Nullable
        private final GtsandboxAddonRegistry registry;

        /** 供 Forge EventBus 构造监听器列表使用。 */
        public RegisterSoundSetsEvent() {
            this(null);
        }

        RegisterSoundSetsEvent(@Nullable GtsandboxAddonRegistry registry) {
            this.registry = registry;
        }

        public void register(GiantessSoundSet soundSet) {
            if (this.registry != null) {
                this.registry.registerSoundSet(soundSet);
            }
        }

        @Override
        public ListenerList getListenerList() {
            return LISTENERS;
        }
    }

    /**
     * 巨大娘台词与语音集注册事件。
     */
    public static final class RegisterDialogueSetsEvent extends Event {
        private static final ListenerList LISTENERS =
                new ListenerList(EventListenerHelper.getListenerList(Event.class));

        @Nullable
        private final GtsandboxAddonRegistry registry;

        /** 供 Forge EventBus 构造监听器列表使用。 */
        public RegisterDialogueSetsEvent() {
            this(null);
        }

        RegisterDialogueSetsEvent(@Nullable GtsandboxAddonRegistry registry) {
            this.registry = registry;
        }

        public void register(GiantessDialogueSet dialogueSet) {
            if (this.registry != null) {
                this.registry.registerDialogueSet(dialogueSet);
            }
        }

        @Override
        public ListenerList getListenerList() {
            return LISTENERS;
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

    /**
     * 巨大娘服务端每 tick 生命周期扩展事件（仅服务端派发）。
     * <p>供角色逻辑扩展包按 {@link #getModelId()} 挂载专属 AI 反应、自主情绪动作播放、
     * 视野事件响应（{@link #getVisionEvent()}）与性格化行为，而无需修改主模组核心代码。</p>
     */
    public static final class GiantessServerTickEvent extends Event {
        private static final ListenerList LISTENERS =
                new ListenerList(EventListenerHelper.getListenerList(Event.class));

        private final ServerLevel level;
        private final GiantessDummyEntity giantess;
        private final String modelId;
        @Nullable
        private final GiantessVisionSystem.VisionEvent visionEvent;

        /** 供 Forge EventBus 构造监听器列表使用。 */
        public GiantessServerTickEvent() {
            this(null, null, "", null);
        }

        public GiantessServerTickEvent(
                @Nullable ServerLevel level,
                @Nullable GiantessDummyEntity giantess,
                String modelId,
                @Nullable GiantessVisionSystem.VisionEvent visionEvent
        ) {
            this.level = level;
            this.giantess = giantess;
            this.modelId = modelId != null ? modelId : "";
            this.visionEvent = visionEvent;
        }

        public ServerLevel getLevel() {
            return this.level;
        }

        public GiantessDummyEntity getGiantess() {
            return this.giantess;
        }

        /** 已规范化的当前模型 ID（如 {@code pack:shalin/shalin}）。 */
        public String getModelId() {
            return this.modelId;
        }

        /** 本 tick 视觉系统消费到的最新认知事件（无事件时为 {@code null}）。 */
        @Nullable
        public GiantessVisionSystem.VisionEvent getVisionEvent() {
            return this.visionEvent;
        }

        @Override
        public ListenerList getListenerList() {
            return LISTENERS;
        }
    }

    /**
     * 玩家普通右键交互巨大娘扩展事件（在控制器与倒地喂食之后派发，双端均会调用以保证交互返回值一致）。
     * <p>供角色扩展包实现投喂偏好食物、抚摸安抚、道具互动等专属逻辑；若扩展包消费了本次交互，
     * 请调用 {@link #setInteractionResult(InteractionResult)} 设为非 {@code PASS} 值。</p>
     */
    public static final class GiantessInteractEvent extends Event {
        private static final ListenerList LISTENERS =
                new ListenerList(EventListenerHelper.getListenerList(Event.class));

        private final GiantessDummyEntity giantess;
        private final String modelId;
        private final Player player;
        private final InteractionHand hand;
        private final ItemStack heldItem;
        private InteractionResult interactionResult = InteractionResult.PASS;

        /** 供 Forge EventBus 构造监听器列表使用。 */
        public GiantessInteractEvent() {
            this(null, "", null, InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        }

        public GiantessInteractEvent(
                @Nullable GiantessDummyEntity giantess,
                String modelId,
                @Nullable Player player,
                InteractionHand hand,
                ItemStack heldItem
        ) {
            this.giantess = giantess;
            this.modelId = modelId != null ? modelId : "";
            this.player = player;
            this.hand = hand;
            this.heldItem = heldItem != null ? heldItem : ItemStack.EMPTY;
        }

        public GiantessDummyEntity getGiantess() {
            return this.giantess;
        }

        public String getModelId() {
            return this.modelId;
        }

        public Player getPlayer() {
            return this.player;
        }

        public InteractionHand getHand() {
            return this.hand;
        }

        public ItemStack getHeldItem() {
            return this.heldItem;
        }

        public InteractionResult getInteractionResult() {
            return this.interactionResult;
        }

        public void setInteractionResult(InteractionResult result) {
            this.interactionResult = result != null ? result : InteractionResult.PASS;
        }

        @Override
        public ListenerList getListenerList() {
            return LISTENERS;
        }
    }
}
