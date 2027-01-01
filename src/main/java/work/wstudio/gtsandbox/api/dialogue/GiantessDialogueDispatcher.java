package work.wstudio.gtsandbox.api.dialogue;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.api.GtsandboxAddonRegistry;
import work.wstudio.gtsandbox.api.sound.GiantessSoundResolver;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.modelpack.ModelPackRegistry;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 巨大娘台词与语音分发器（服务端权威，双端安全）。
 * 根据模型绑定的 {@link GiantessDialogueSet} 按权重选取台词并受冷却时间保护。
 */
public final class GiantessDialogueDispatcher {

    private static final Map<UUID, Long> LAST_TRIGGER_GAME_TIME = new ConcurrentHashMap<>();

    private GiantessDialogueDispatcher() {
    }

    /**
     * 尝试触发一次台词与可选语音播放。
     *
     * @param speaker     巨大娘实体
     * @param modelId     当前模型 ID
     * @param target      交互目标玩家（为空则不发送文本，仅在有语音时播放声音）
     * @param trigger     触发时机
     */
    public static void tryTrigger(
            LivingEntity speaker,
            @Nullable String modelId,
            @Nullable Entity target,
            GiantessDialogueTrigger trigger
    ) {
        if (speaker.level().isClientSide() || trigger == null) {
            return;
        }
        GiantessDialogueSet set = ModelPackRegistry.getInstance().getDialogueSetForModel(modelId);
        if (set == null) {
            set = GtsandboxAddonRegistry.getInstance().getDialogueSetForModel(modelId);
        }
        if (set == null) {
            return;
        }
        List<GiantessDialogueLine> lines = set.getLines(trigger);
        if (lines.isEmpty()) {
            return;
        }

        long now = speaker.level().getGameTime();
        long prev = LAST_TRIGGER_GAME_TIME.getOrDefault(speaker.getUUID(), Long.MIN_VALUE / 2);
        if (now - prev < set.getCooldownTicks()) {
            return;
        }

        GiantessDialogueLine chosen = pickWeightedLine(lines, speaker.getRandom());
        if (chosen == null) {
            return;
        }
        LAST_TRIGGER_GAME_TIME.put(speaker.getUUID(), now);

        if (target instanceof ServerPlayer serverPlayer) {
            serverPlayer.displayClientMessage(chosen.toComponent(), !chosen.sendToChat());
        }
        if (chosen.voiceSound() != null) {
            if (speaker instanceof GiantessDummyEntity giantess) {
                GiantessSoundResolver.playVoiceScaled(
                        speaker.level(),
                        chosen.voiceSound(),
                        speaker.getX(), speaker.getEyeY(), speaker.getZ(),
                        chosen.voiceVolume(),
                        chosen.voicePitch(),
                        giantess.getGiantessScale()
                );
            } else {
                speaker.level().playSound(
                        null,
                        speaker.getX(), speaker.getEyeY(), speaker.getZ(),
                        chosen.voiceSound(),
                        SoundSource.NEUTRAL,
                        chosen.voiceVolume(),
                        chosen.voicePitch()
                );
            }
        }
    }

    /**
     * 清理已移除实体的冷却记录，避免长期运行产生内存残留。
     */
    public static void forget(UUID entityUuid) {
        if (entityUuid != null) {
            LAST_TRIGGER_GAME_TIME.remove(entityUuid);
        }
    }

    @Nullable
    private static GiantessDialogueLine pickWeightedLine(List<GiantessDialogueLine> lines, RandomSource random) {
        int totalWeight = 0;
        for (GiantessDialogueLine line : lines) {
            totalWeight += Math.max(0, line.weight());
        }
        if (totalWeight <= 0) {
            return null;
        }
        int roll = random.nextInt(totalWeight);
        int cursor = 0;
        for (GiantessDialogueLine line : lines) {
            cursor += Math.max(0, line.weight());
            if (roll < cursor) {
                return line;
            }
        }
        return lines.get(0);
    }
}
