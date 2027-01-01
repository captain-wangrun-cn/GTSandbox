package work.wstudio.gtsandbox.api.sound;

import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.api.GtsandboxAddonRegistry;
import work.wstudio.gtsandbox.modelpack.ModelPackRegistry;

/**
 * 巨大娘音效解析与播放助手（双端安全）。
 * 优先查找当前模型绑定的模型包或扩展包音效集；未覆写时自动回退至原版默认 {@link SoundEvent}。
 */
public final class GiantessSoundResolver {

    private GiantessSoundResolver() {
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
            SoundEvent fallbackSound,
            float volume,
            float pitch
    ) {
        GiantessSoundSet soundSet = resolveSoundSet(modelId);
        GiantessSoundSet.SoundOverride override = soundSet != null ? soundSet.getOverride(slot) : null;
        if (override == null) {
            level.playSound(null, x, y, z, fallbackSound, source, volume, pitch);
            return;
        }
        level.playSound(
                null, x, y, z,
                override.soundEvent(), source,
                volume * override.volumeMultiplier(),
                pitch * override.pitchMultiplier()
        );
        if (override.keepFallbackLayer()) {
            level.playSound(null, x, y, z, fallbackSound, source, volume, pitch);
        }
    }

    /**
     * 为玩家播放攀爬音效（兼容模型包与扩展包覆写）。
     */
    public static void playForPlayer(
            Player player,
            @Nullable String modelId,
            GiantessSoundSlot slot,
            SoundEvent fallbackSound,
            float volume,
            float pitch
    ) {
        GiantessSoundSet soundSet = resolveSoundSet(modelId);
        GiantessSoundSet.SoundOverride override = soundSet != null ? soundSet.getOverride(slot) : null;
        if (override == null) {
            player.playSound(fallbackSound, volume, pitch);
            return;
        }
        player.playSound(
                override.soundEvent(),
                volume * override.volumeMultiplier(),
                pitch * override.pitchMultiplier()
        );
        if (override.keepFallbackLayer()) {
            player.playSound(fallbackSound, volume, pitch);
        }
    }
}
