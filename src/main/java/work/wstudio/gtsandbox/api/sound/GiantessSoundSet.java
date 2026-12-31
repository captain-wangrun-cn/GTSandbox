package work.wstudio.gtsandbox.api.sound;

import net.minecraft.sounds.SoundEvent;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * 扩展包自定义音效集（双端安全）。
 * 每个槽位可单独覆写 {@link SoundEvent}、音量/音高倍率以及是否保留原版默认音层叠加。
 */
public final class GiantessSoundSet {

    /**
     * 单个槽位的自定义音效覆盖定义。
     */
    public record SoundOverride(
            SoundEvent soundEvent,
            float volumeMultiplier,
            float pitchMultiplier,
            boolean keepFallbackLayer
    ) {
        public SoundOverride(SoundEvent soundEvent) {
            this(soundEvent, 1.0F, 1.0F, false);
        }
    }

    private final String soundSetId;
    private final String addonId;
    private final Map<GiantessSoundSlot, SoundOverride> overrides;

    private GiantessSoundSet(String soundSetId, String addonId, Map<GiantessSoundSlot, SoundOverride> overrides) {
        this.soundSetId = soundSetId;
        this.addonId = addonId;
        this.overrides = Collections.unmodifiableMap(new EnumMap<>(overrides));
    }

    public String getSoundSetId() {
        return this.soundSetId;
    }

    public String getAddonId() {
        return this.addonId;
    }

    @Nullable
    public SoundOverride getOverride(GiantessSoundSlot slot) {
        return this.overrides.get(slot);
    }

    public Map<GiantessSoundSlot, SoundOverride> getOverrides() {
        return this.overrides;
    }

    public static Builder builder(String addonId, String name) {
        return new Builder(addonId, name);
    }

    public static final class Builder {
        private final String addonId;
        private final String soundSetId;
        private final Map<GiantessSoundSlot, SoundOverride> overrides = new EnumMap<>(GiantessSoundSlot.class);

        private Builder(String addonId, String name) {
            this.addonId = addonId;
            this.soundSetId = addonId + ":" + name;
        }

        public Builder override(GiantessSoundSlot slot, SoundEvent soundEvent) {
            return this.override(slot, soundEvent, 1.0F, 1.0F, false);
        }

        public Builder override(
                GiantessSoundSlot slot,
                SoundEvent soundEvent,
                float volumeMultiplier,
                float pitchMultiplier,
                boolean keepFallbackLayer
        ) {
            if (slot != null && soundEvent != null) {
                this.overrides.put(
                        slot,
                        new SoundOverride(soundEvent, volumeMultiplier, pitchMultiplier, keepFallbackLayer)
                );
            }
            return this;
        }

        public GiantessSoundSet build() {
            return new GiantessSoundSet(this.soundSetId, this.addonId, this.overrides);
        }
    }
}
