package work.wstudio.gtsandbox.modelpack;

import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.model.GiantessBoneSlot;
import work.wstudio.gtsandbox.model.GiantessModelDescriptor;
import work.wstudio.gtsandbox.model.GiantessRigProportions;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

import java.util.List;
import java.util.Map;

/**
 * 纯数据模型包（Model Pack）清单数据结构（双端安全，零客户端类引用）。
 * <p>模型包位于运行目录 {@code data/gtsandbox/models/} 下（支持 {@code .zip} 或解压目录），
 * 仅承载静态资产与声明式配置（模型、动画、贴图、骨骼映射、台词文本、音效槽位映射），不包含任何可执行代码。</p>
 */
public record ModelPackManifest(
        int formatVersion,
        String packId,
        String displayName,
        String version,
        String author,
        String license,
        String description,
        String sha256,
        List<ModelEntry> models,
        Map<String, String> aliases
) {
    /** 当前支持的模型包清单格式版本。 */
    public static final int CURRENT_FORMAT_VERSION = 1;

    /** 模型包清单固定文件名。 */
    public static final String MANIFEST_FILE_NAME = "modelpack.json";

    /** 模型包默认路径与目录前缀。 */
    public static final String FOLDER_NAME = "data/gtsandbox/models";

    /**
     * 对齐微调参数（对应客户端 {@code SkeletonBoneMapper.AlignmentOverride} 的双端安全等价结构）。
     */
    public record AlignmentConfig(
            boolean autoNormalize,
            @Nullable Float scaleOverride,
            float yOffsetPx,
            boolean forwardFlip180
    ) {
        public static final AlignmentConfig DEFAULT = new AlignmentConfig(true, null, 0.0F, false);
    }

    /**
     * 模型包中单个角色的声明定义。
     */
    public record ModelEntry(
            String modelId,
            String packId,
            String name,
            String displayName,
            String author,
            String license,
            String description,
            boolean softClothStyle,
            String geoPath,
            String texturePath,
            @Nullable String animationPath,
            @Nullable String idleAnimation,
            @Nullable String dialoguePath,
            @Nullable String soundPath,
            Map<GiantessBoneSlot, String> boneOverrides,
            AlignmentConfig alignment,
            GiantessModelDescriptor.HorizonPalette horizonPalette,
            String rigSummary
    ) {
        /**
         * 转换为共享目录描述符；官方内置模型包标记为 {@link GiantessModelDescriptor.ModelSource#BUILTIN}，
         * 其余第三方模型包标记为 {@link GiantessModelDescriptor.ModelSource#MODEL_PACK}。
         */
        public GiantessModelDescriptor toDescriptor(boolean builtin) {
            return new GiantessModelDescriptor(
                    this.modelId,
                    this.displayName,
                    this.author,
                    this.license,
                    this.description,
                    !builtin,
                    this.softClothStyle,
                    this.horizonPalette != null
                            ? this.horizonPalette
                            : GiantessModelDescriptor.HorizonPalette.ANIME_DEFAULT,
                    ModelAlignmentMetrics.IDENTITY,
                    GiantessRigProportions.STANDARD,
                    this.rigSummary != null && !this.rigSummary.isBlank()
                            ? this.rigSummary
                            : (builtin ? "内置模型包" : "纯数据模型包"),
                    builtin
                            ? GiantessModelDescriptor.ModelSource.BUILTIN
                            : GiantessModelDescriptor.ModelSource.MODEL_PACK
            );
        }
    }
}
