package work.wstudio.gtsandbox.api.sound;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.api.GtsandboxAddonRegistry;
import work.wstudio.gtsandbox.client.fx.GiantessAcousticEngine;
import work.wstudio.gtsandbox.modelpack.ModelPackRegistry;
import work.wstudio.gtsandbox.network.AcousticSoundPackets;

/**
 * 巨大娘音效解析与播放助手（双端安全）。
 * 优先查找当前模型绑定的模型包或扩展包音效集；未覆写时自动回退至原版默认 {@link SoundEvent}。
 * 同时提供尺度驱动空间化播放入口（{@link #playScaled} / {@link #playVoiceScaled}）。
 */
public final class GiantessSoundResolver {

    private GiantessSoundResolver() {
    }

    /**
     * 计算指定巨大娘体型对应的可听声场半径（单位：格，双端共享）：
     * 语音播报与聊天框文字范围共用此半径，确保「声音范围内的人听得见、看得见，远了就没有」。
     */
    public static float computeHearingRadius(float giantessScale, boolean isVoice) {
        float clampedScale = Math.max(1.5F, giantessScale);
        if (isVoice) {
            return Mth.clamp(28.0F + clampedScale * 2.6F, 36.0F, 512.0F);
        }
        return Mth.clamp(36.0F + clampedScale * 3.4F, 48.0F, 512.0F);
    }

    @Nullable
    private static GiantessSoundSet resolveSoundSet(@Nullable String modelId) {
        GiantessSoundSet packSet = ModelPackRegistry.getInstance().getSoundSetForModel(modelId);
        if (packSet != null) {
            return packSet;
        }
        return GtsandboxAddonRegistry.getInstance().getSoundSetForModel(modelId);
    }

    /**
     * 在世界坐标处播放指定槽位的音效（服务端广播 / 客户端本地均可调用）。
     */
    public static void play(
            Level level,
            @Nullable String modelId,
            GiantessSoundSlot slot,
            double x, double y, double z,
            SoundSource source,
            @Nullable SoundEvent fallbackSound,
            float volume,
            float pitch
    ) {
        GiantessSoundSet soundSet = resolveSoundSet(modelId);
        GiantessSoundSet.SoundOverride override = soundSet != null ? soundSet.getOverride(slot) : null;
        if (override == null) {
            if (fallbackSound != null) {
                level.playSound(null, x, y, z, fallbackSound, source, volume, pitch);
            }
            return;
        }
        level.playSound(
                null, x, y, z,
                override.soundEvent(), source,
                volume * override.volumeMultiplier(),
                pitch * override.pitchMultiplier()
        );
        if (override.keepFallbackLayer() && fallbackSound != null) {
            level.playSound(null, x, y, z, fallbackSound, source, volume, pitch);
        }
    }

    /**
     * 按巨大娘尺度空间化播放槽位音效：自动通过 {@link AcousticSoundPackets} 发送至附近客户端，
     * 由 {@link GiantessAcousticEngine} 进行对数降调、远距低通近似与巨型回声调度。
     */
    public static void playScaled(
            Level level,
            @Nullable String modelId,
            GiantessSoundSlot slot,
            double x, double y, double z,
            SoundSource source,
            @Nullable SoundEvent fallbackSound,
            float volume,
            float pitch,
            float giantessScale,
            boolean isVoice
    ) {
        playScaled(level, modelId, slot, x, y, z, source, fallbackSound, volume, pitch, giantessScale, isVoice,
                -1, isVoice ? AcousticSoundPackets.PRIORITY_VOICE_ACTION : AcousticSoundPackets.PRIORITY_SFX);
    }

    /**
     * 按巨大娘尺度空间化播放槽位音效（带发声实体 ID 与语音优先级，支持客户端实时跟随与单通道防叠音）。
     */
    public static void playScaled(
            Level level,
            @Nullable String modelId,
            GiantessSoundSlot slot,
            double x, double y, double z,
            SoundSource source,
            @Nullable SoundEvent fallbackSound,
            float volume,
            float pitch,
            float giantessScale,
            boolean isVoice,
            int speakerEntityId,
            int voicePriority
    ) {
        GiantessSoundSet soundSet = resolveSoundSet(modelId);
        GiantessSoundSet.SoundOverride override = soundSet != null ? soundSet.getOverride(slot) : null;
        if (override == null) {
            if (fallbackSound != null) {
                dispatchScaledSound(level, fallbackSound, source, x, y, z, volume, pitch, giantessScale,
                        isVoice, speakerEntityId, voicePriority);
            }
            return;
        }
        dispatchScaledSound(
                level,
                override.soundEvent(),
                source,
                x, y, z,
                volume * override.volumeMultiplier(),
                pitch * override.pitchMultiplier(),
                giantessScale,
                isVoice,
                speakerEntityId,
                voicePriority
        );
        if (override.keepFallbackLayer() && fallbackSound != null) {
            dispatchScaledSound(level, fallbackSound, source, x, y, z, volume, pitch, giantessScale,
                    isVoice, speakerEntityId, voicePriority);
        }
    }

    /**
     * 按巨大娘尺度空间化播放角色语音事件（克制降调以保留人声辨识度，超 20x 追加轻度空旷回声）。
     */
    public static void playVoiceScaled(
            Level level,
            SoundEvent voiceSound,
            double x, double y, double z,
            float volume,
            float pitch,
            float giantessScale
    ) {
        playVoiceScaled(level, voiceSound, x, y, z, volume, pitch, giantessScale,
                -1, AcousticSoundPackets.PRIORITY_VOICE_ACTION);
    }

    /**
     * 按巨大娘尺度空间化播放角色语音事件（携带发声实体 ID 与优先级，供客户端实时追踪防淡出与单通道防叠音）。
     */
    public static void playVoiceScaled(
            Level level,
            SoundEvent voiceSound,
            double x, double y, double z,
            float volume,
            float pitch,
            float giantessScale,
            int speakerEntityId,
            int voicePriority
    ) {
        if (voiceSound == null) {
            return;
        }
        dispatchScaledSound(level, voiceSound, SoundSource.NEUTRAL, x, y, z, volume, pitch, giantessScale,
                true, speakerEntityId, voicePriority);
    }

    private static void dispatchScaledSound(
            Level level,
            SoundEvent soundEvent,
            SoundSource source,
            double x, double y, double z,
            float volume,
            float pitch,
            float giantessScale,
            boolean isVoice,
            int speakerEntityId,
            int voicePriority
    ) {
        if (level == null || soundEvent == null || volume <= 0.001F) {
            return;
        }
        if (level instanceof ServerLevel serverLevel) {
            AcousticSoundPackets.sendToNearby(
                    serverLevel, soundEvent, source, x, y, z, volume, pitch, giantessScale,
                    isVoice, speakerEntityId, voicePriority);
            return;
        }
        if (level.isClientSide()) {
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> GiantessAcousticEngine.playLocalScaled(
                    soundEvent, source, x, y, z, volume, pitch, giantessScale, isVoice, speakerEntityId, voicePriority));
        }
    }

    /**
     * 为玩家播放攀爬音效（兼容模型包与扩展包覆写）。
     */
    public static void playForPlayer(
            Player player,
            @Nullable String modelId,
            GiantessSoundSlot slot,
            @Nullable SoundEvent fallbackSound,
            float volume,
            float pitch
    ) {
        GiantessSoundSet soundSet = resolveSoundSet(modelId);
        GiantessSoundSet.SoundOverride override = soundSet != null ? soundSet.getOverride(slot) : null;
        if (override == null) {
            if (fallbackSound != null) {
                player.playSound(fallbackSound, volume, pitch);
            }
            return;
        }
        player.playSound(
                override.soundEvent(),
                volume * override.volumeMultiplier(),
                pitch * override.pitchMultiplier()
        );
        if (override.keepFallbackLayer() && fallbackSound != null) {
            player.playSound(fallbackSound, volume, pitch);
        }
    }
}
