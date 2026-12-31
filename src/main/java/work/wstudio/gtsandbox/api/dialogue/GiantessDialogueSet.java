package work.wstudio.gtsandbox.api.dialogue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 扩展包自定义台词与语音集（双端安全）。
 */
public final class GiantessDialogueSet {

    private final String dialogueSetId;
    private final String addonId;
    private final int cooldownTicks;
    private final Map<GiantessDialogueTrigger, List<GiantessDialogueLine>> linesByTrigger;

    private GiantessDialogueSet(
            String dialogueSetId,
            String addonId,
            int cooldownTicks,
            Map<GiantessDialogueTrigger, List<GiantessDialogueLine>> linesByTrigger
    ) {
        this.dialogueSetId = dialogueSetId;
        this.addonId = addonId;
        this.cooldownTicks = Math.max(0, cooldownTicks);
        EnumMap<GiantessDialogueTrigger, List<GiantessDialogueLine>> frozen =
                new EnumMap<>(GiantessDialogueTrigger.class);
        for (Map.Entry<GiantessDialogueTrigger, List<GiantessDialogueLine>> entry : linesByTrigger.entrySet()) {
            frozen.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        this.linesByTrigger = Collections.unmodifiableMap(frozen);
    }

    public String getDialogueSetId() {
        return this.dialogueSetId;
    }

    public String getAddonId() {
        return this.addonId;
    }

    public int getCooldownTicks() {
        return this.cooldownTicks;
    }

    public List<GiantessDialogueLine> getLines(GiantessDialogueTrigger trigger) {
        return this.linesByTrigger.getOrDefault(trigger, List.of());
    }

    public int getTotalLineCount() {
        int count = 0;
        for (List<GiantessDialogueLine> list : this.linesByTrigger.values()) {
            count += list.size();
        }
        return count;
    }

    public static Builder builder(String addonId, String name) {
        return new Builder(addonId, name);
    }

    public static final class Builder {
        private final String addonId;
        private final String dialogueSetId;
        private int cooldownTicks = 60;
        private final Map<GiantessDialogueTrigger, List<GiantessDialogueLine>> lines =
                new EnumMap<>(GiantessDialogueTrigger.class);

        private Builder(String addonId, String name) {
            this.addonId = addonId;
            this.dialogueSetId = addonId + ":" + name;
        }

        public Builder cooldownTicks(int cooldownTicks) {
            this.cooldownTicks = Math.max(0, cooldownTicks);
            return this;
        }

        public Builder addLine(GiantessDialogueTrigger trigger, GiantessDialogueLine line) {
            if (trigger != null && line != null && line.weight() > 0) {
                this.lines.computeIfAbsent(trigger, ignored -> new ArrayList<>()).add(line);
            }
            return this;
        }

        public GiantessDialogueSet build() {
            return new GiantessDialogueSet(this.dialogueSetId, this.addonId, this.cooldownTicks, this.lines);
        }
    }
}
