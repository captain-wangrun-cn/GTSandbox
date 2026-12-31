package work.wstudio.gtsandbox.api.dialogue;

import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvent;
import org.jetbrains.annotations.Nullable;

/**
 * 单条台词/语音定义（双端安全）。
 *
 * @param textOrKey    本地化翻译键（当 {@code translatable = true}）或纯文本
 * @param translatable 是否作为 {@link Component#translatable(String, Object...)} 渲染
 * @param voiceSound   可选联动语音音效
 * @param voiceVolume  语音音量（默认 1.0）
 * @param voicePitch   语音音高（默认 1.0）
 * @param weight       同触发时机多条台词的随机权重（需 > 0）
 * @param sendToChat   {@code true} 发到聊天栏，{@code false} 显示在 ActionBar 提示栏
 */
public record GiantessDialogueLine(
        String textOrKey,
        boolean translatable,
        @Nullable SoundEvent voiceSound,
        float voiceVolume,
        float voicePitch,
        int weight,
        boolean sendToChat
) {
    public Component toComponent(Object... args) {
        if (this.translatable) {
            return Component.translatable(this.textOrKey, args);
        }
        return Component.literal(this.textOrKey);
    }

    public static GiantessDialogueLine translatable(String key, @Nullable SoundEvent voiceSound) {
        return new GiantessDialogueLine(key, true, voiceSound, 1.0F, 1.0F, 1, false);
    }

    public static GiantessDialogueLine literal(String text, @Nullable SoundEvent voiceSound) {
        return new GiantessDialogueLine(text, false, voiceSound, 1.0F, 1.0F, 1, false);
    }
}
