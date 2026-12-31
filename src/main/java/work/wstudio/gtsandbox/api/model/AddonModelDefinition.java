package work.wstudio.gtsandbox.api.model;

import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.model.GiantessModelDescriptor;
import work.wstudio.gtsandbox.model.GiantessRigProportions;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

/**
 * 扩展包注册的巨大娘角色模型定义（双端安全，不含任何客户端渲染类）。
 */
public record AddonModelDefinition(
        String modelId,
        String addonId,
        String displayName,
        String author,
        String license,
        String description,
        boolean softClothStyle,
        GiantessModelDescriptor.HorizonPalette horizonPalette,
        GiantessRigProportions defaultProportions,
        @Nullable String soundSetId,
        @Nullable String dialogueSetId,
        String rigSummary
) {
    public GiantessModelDescriptor toDescriptor() {
        return new GiantessModelDescriptor(
                this.modelId,
                this.displayName,
                this.author,
                this.license,
                this.description,
                true,
                this.softClothStyle,
                this.horizonPalette != null
                        ? this.horizonPalette
                        : GiantessModelDescriptor.HorizonPalette.ANIME_DEFAULT,
                ModelAlignmentMetrics.IDENTITY,
                this.defaultProportions != null
                        ? this.defaultProportions
                        : GiantessRigProportions.STANDARD,
                this.rigSummary != null && !this.rigSummary.isBlank()
                        ? this.rigSummary
                        : "扩展包自定义模型"
        );
    }

    public static Builder builder(String addonId, String modelName) {
        return new Builder(addonId, modelName);
    }

    /**
     * 链式构造器：自动生成 {@code ext:<addonId>/<modelName>} 命名空间模型 ID，避免多扩展包冲突。
     */
    public static final class Builder {
        private final String addonId;
        private final String modelId;
        private String displayName;
        private String author = "扩展包";
        private String license = "未声明";
        private String description = "";
        private boolean softClothStyle = true;
        private GiantessModelDescriptor.HorizonPalette horizonPalette =
                GiantessModelDescriptor.HorizonPalette.ANIME_DEFAULT;
        private GiantessRigProportions defaultProportions = GiantessRigProportions.STANDARD;
        @Nullable
        private String soundSetId;
        @Nullable
        private String dialogueSetId;
        private String rigSummary = "扩展包自定义模型";

        private Builder(String addonId, String modelName) {
            this.addonId = addonId;
            this.modelId = "ext:" + addonId + "/" + modelName;
            this.displayName = modelName;
        }

        public Builder displayName(String displayName) {
            this.displayName = displayName;
            return this;
        }

        public Builder author(String author) {
            this.author = author;
            return this;
        }

        public Builder license(String license) {
            this.license = license;
            return this;
        }

        public Builder description(String description) {
            this.description = description;
            return this;
        }

        public Builder softClothStyle(boolean softClothStyle) {
            this.softClothStyle = softClothStyle;
            return this;
        }

        public Builder horizonPalette(GiantessModelDescriptor.HorizonPalette horizonPalette) {
            this.horizonPalette = horizonPalette;
            return this;
        }

        public Builder defaultProportions(GiantessRigProportions defaultProportions) {
            this.defaultProportions = defaultProportions;
            return this;
        }

        public Builder soundSetId(@Nullable String soundSetId) {
            this.soundSetId = soundSetId;
            return this;
        }

        public Builder dialogueSetId(@Nullable String dialogueSetId) {
            this.dialogueSetId = dialogueSetId;
            return this;
        }

        public Builder rigSummary(String rigSummary) {
            this.rigSummary = rigSummary;
            return this;
        }

        public AddonModelDefinition build() {
            return new AddonModelDefinition(
                    this.modelId,
                    this.addonId,
                    this.displayName,
                    this.author,
                    this.license,
                    this.description,
                    this.softClothStyle,
                    this.horizonPalette,
                    this.defaultProportions,
                    this.soundSetId,
                    this.dialogueSetId,
                    this.rigSummary
            );
        }
    }
}
