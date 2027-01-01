package work.wstudio.gtsandbox.registry;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

import work.wstudio.gtsandbox.Gtsandbox;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模组自定义音效与角色语音注册表（双端安全）：
 * <ul>
 *   <li>沙林情绪短语音（5 槽位，各对应 {@code sounds.json} 中的多变体随机池）；</li>
 *   <li>沙林专属台词语音（36 条逐句精确匹配，确保台词字幕与播报语音一一对应）。</li>
 * </ul>
 */
public final class ModSounds {

    public static final DeferredRegister<SoundEvent> SOUND_EVENTS =
            DeferredRegister.create(ForgeRegistries.SOUND_EVENTS, Gtsandbox.MODID);

    private static final Map<String, RegistryObject<SoundEvent>> ALL_SHALIN_SOUNDS = new LinkedHashMap<>();

    // ==================== 沙林情绪语音槽（5 汇总槽 + 11 逐句精确事件） ====================
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_SURPRISE = registerShalin("shalin.voice.surprise");
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_HAPPY = registerShalin("shalin.voice.happy");
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_HURT = registerShalin("shalin.voice.hurt");
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_SOB = registerShalin("shalin.voice.sob");
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_RELIEF = registerShalin("shalin.voice.relief");

    public static final RegistryObject<SoundEvent> SHALIN_VOICE_SURPRISE_01 = registerShalin("shalin.voice.surprise_01");
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_SURPRISE_02 = registerShalin("shalin.voice.surprise_02");
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_HAPPY_01 = registerShalin("shalin.voice.happy_01");
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_HAPPY_02 = registerShalin("shalin.voice.happy_02");
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_HURT_01 = registerShalin("shalin.voice.hurt_01");
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_HURT_02 = registerShalin("shalin.voice.hurt_02");
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_SOB_01 = registerShalin("shalin.voice.sob_01");
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_SOB_02 = registerShalin("shalin.voice.sob_02");
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_RELIEF_01 = registerShalin("shalin.voice.relief_01");
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_RELIEF_02 = registerShalin("shalin.voice.relief_02");
    public static final RegistryObject<SoundEvent> SHALIN_VOICE_RELIEF_03 = registerShalin("shalin.voice.relief_03");

    // ==================== 沙林台词逐句语音（34 句） ====================
    public static final RegistryObject<SoundEvent> SHALIN_GRAB_HOLD_01 = registerShalin("shalin.dialogue.grab_hold_01");
    public static final RegistryObject<SoundEvent> SHALIN_GRAB_HOLD_02 = registerShalin("shalin.dialogue.grab_hold_02");
    public static final RegistryObject<SoundEvent> SHALIN_GRAB_HOLD_03 = registerShalin("shalin.dialogue.grab_hold_03");

    public static final RegistryObject<SoundEvent> SHALIN_PICKUP_SINGLE_01 = registerShalin("shalin.dialogue.pickup_single_01");
    public static final RegistryObject<SoundEvent> SHALIN_PICKUP_SINGLE_02 = registerShalin("shalin.dialogue.pickup_single_02");
    public static final RegistryObject<SoundEvent> SHALIN_PICKUP_SINGLE_03 = registerShalin("shalin.dialogue.pickup_single_03");

    public static final RegistryObject<SoundEvent> SHALIN_PLACE_DOWN_01 = registerShalin("shalin.dialogue.place_down_01");
    public static final RegistryObject<SoundEvent> SHALIN_PLACE_DOWN_02 = registerShalin("shalin.dialogue.place_down_02");
    public static final RegistryObject<SoundEvent> SHALIN_PLACE_DOWN_03 = registerShalin("shalin.dialogue.place_down_03");
    public static final RegistryObject<SoundEvent> SHALIN_PLACE_DOWN_04 = registerShalin("shalin.dialogue.place_down_04");

    public static final RegistryObject<SoundEvent> SHALIN_PLACE_SHOULDER_01 = registerShalin("shalin.dialogue.place_shoulder_01");
    public static final RegistryObject<SoundEvent> SHALIN_PLACE_SHOULDER_02 = registerShalin("shalin.dialogue.place_shoulder_02");
    public static final RegistryObject<SoundEvent> SHALIN_PLACE_SHOULDER_03 = registerShalin("shalin.dialogue.place_shoulder_03");

    public static final RegistryObject<SoundEvent> SHALIN_THROW_PREPARE_01 = registerShalin("shalin.dialogue.throw_prepare_01");
    public static final RegistryObject<SoundEvent> SHALIN_THROW_PREPARE_02 = registerShalin("shalin.dialogue.throw_prepare_02");
    public static final RegistryObject<SoundEvent> SHALIN_THROW_PREPARE_03 = registerShalin("shalin.dialogue.throw_prepare_03");

    public static final RegistryObject<SoundEvent> SHALIN_THROW_LAUNCH_01 = registerShalin("shalin.dialogue.throw_launch_01");
    public static final RegistryObject<SoundEvent> SHALIN_THROW_LAUNCH_02 = registerShalin("shalin.dialogue.throw_launch_02");

    public static final RegistryObject<SoundEvent> SHALIN_STOMP_ATTACK_01 = registerShalin("shalin.dialogue.stomp_attack_01");
    public static final RegistryObject<SoundEvent> SHALIN_STOMP_ATTACK_02 = registerShalin("shalin.dialogue.stomp_attack_02");
    public static final RegistryObject<SoundEvent> SHALIN_STOMP_ATTACK_03 = registerShalin("shalin.dialogue.stomp_attack_03");

    public static final RegistryObject<SoundEvent> SHALIN_PALM_SLAM_01 = registerShalin("shalin.dialogue.palm_slam_01");
    public static final RegistryObject<SoundEvent> SHALIN_PALM_SLAM_02 = registerShalin("shalin.dialogue.palm_slam_02");

    public static final RegistryObject<SoundEvent> SHALIN_FOLLOW_START_01 = registerShalin("shalin.dialogue.follow_start_01");
    public static final RegistryObject<SoundEvent> SHALIN_FOLLOW_START_02 = registerShalin("shalin.dialogue.follow_start_02");
    public static final RegistryObject<SoundEvent> SHALIN_FOLLOW_START_03 = registerShalin("shalin.dialogue.follow_start_03");

    public static final RegistryObject<SoundEvent> SHALIN_FOLLOW_STOP_01 = registerShalin("shalin.dialogue.follow_stop_01");
    public static final RegistryObject<SoundEvent> SHALIN_FOLLOW_STOP_02 = registerShalin("shalin.dialogue.follow_stop_02");

    public static final RegistryObject<SoundEvent> SHALIN_POSTURE_CHANGE_01 = registerShalin("shalin.dialogue.posture_change_01");
    public static final RegistryObject<SoundEvent> SHALIN_POSTURE_CHANGE_02 = registerShalin("shalin.dialogue.posture_change_02");
    public static final RegistryObject<SoundEvent> SHALIN_POSTURE_CHANGE_03 = registerShalin("shalin.dialogue.posture_change_03");

    public static final RegistryObject<SoundEvent> SHALIN_VISION_SPOTTED_01 = registerShalin("shalin.dialogue.vision_spotted_01");
    public static final RegistryObject<SoundEvent> SHALIN_VISION_SPOTTED_02 = registerShalin("shalin.dialogue.vision_spotted_02");
    public static final RegistryObject<SoundEvent> SHALIN_VISION_SPOTTED_03 = registerShalin("shalin.dialogue.vision_spotted_03");

    public static final RegistryObject<SoundEvent> SHALIN_VISION_LOST_01 = registerShalin("shalin.dialogue.vision_lost_01");
    public static final RegistryObject<SoundEvent> SHALIN_VISION_LOST_02 = registerShalin("shalin.dialogue.vision_lost_02");

    private ModSounds() {
    }

    private static RegistryObject<SoundEvent> registerShalin(String path) {
        RegistryObject<SoundEvent> registered = SOUND_EVENTS.register(
                path,
                () -> SoundEvent.createVariableRangeEvent(
                        ResourceLocation.fromNamespaceAndPath(Gtsandbox.MODID, path))
        );
        ALL_SHALIN_SOUNDS.put(path, registered);
        return registered;
    }

    /**
     * 将自定义音效延迟注册器挂载到 Mod 事件总线。
     */
    public static void register(IEventBus eventBus) {
        SOUND_EVENTS.register(eventBus);
    }

    /**
     * 返回所有已注册的沙林语音事件短键名（供调试指令自动补全）。
     */
    public static List<String> getAllShalinSoundKeys() {
        return List.copyOf(ALL_SHALIN_SOUNDS.keySet());
    }

    /**
     * 按短键名（如 {@code shalin.voice.happy}）获取对应的 {@link SoundEvent}，不存在时返回 {@code null}。
     */
    @org.jetbrains.annotations.Nullable
    public static SoundEvent findShalinSound(String key) {
        RegistryObject<SoundEvent> holder = ALL_SHALIN_SOUNDS.get(key);
        return holder != null && holder.isPresent() ? holder.get() : null;
    }

    /**
     * 返回只读映射视图。
     */
    public static Map<String, RegistryObject<SoundEvent>> getShalinSoundMap() {
        return Collections.unmodifiableMap(ALL_SHALIN_SOUNDS);
    }
}
