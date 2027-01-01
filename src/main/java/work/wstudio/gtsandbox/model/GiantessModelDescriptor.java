package work.wstudio.gtsandbox.model;

/**
 * 巨大娘模型描述符（双端安全，零客户端类引用）。
 * 用于统一表达内置模型与外置模型包的元信息、风格、远景剪影调色板与骨架对齐摘要。
 */
public record GiantessModelDescriptor(
        String modelId,
        String displayName,
        String author,
        String license,
        String description,
        boolean external,
        boolean softClothStyle,
        HorizonPalette horizonPalette,
        ModelAlignmentMetrics alignment,
        GiantessRigProportions rigProportions,
        String rigSummary
) {
    /**
     * 超远距地平线剪影调色板（RGB 范围 0.0 ~ 1.0）。
     */
    public record HorizonPalette(
            float legR, float legG, float legB,
            float skirtR, float skirtG, float skirtB,
            float torsoR, float torsoG, float torsoB,
            float armR, float armG, float armB,
            float headR, float headG, float headB,
            float hairR, float hairG, float hairB,
            boolean animeSilhouette
    ) {
        /** 内置体素白模剪影色 */
        public static final HorizonPalette DUMMY_DEFAULT = new HorizonPalette(
                0.30F, 0.37F, 0.46F,
                0.27F, 0.41F, 0.51F,
                0.36F, 0.52F, 0.64F,
                0.46F, 0.64F, 0.72F,
                0.76F, 0.81F, 0.86F,
                0.44F, 0.62F, 0.72F,
                false
        );

        /** 内置秦弦动漫剪影色 */
        public static final HorizonPalette ANIME_DEFAULT = new HorizonPalette(
                0.90F, 0.91F, 0.95F,
                0.20F, 0.22F, 0.27F,
                0.87F, 0.93F, 0.99F,
                0.82F, 0.90F, 0.98F,
                0.96F, 0.86F, 0.80F,
                0.94F, 0.96F, 0.99F,
                true
        );

        /** 内置艾琳（白外套版）剪影色 */
        public static final HorizonPalette AILEEN_COAT_DEFAULT = new HorizonPalette(
                0.18F, 0.20F, 0.25F,
                0.92F, 0.94F, 0.98F,
                0.93F, 0.95F, 0.99F,
                0.90F, 0.93F, 0.98F,
                0.96F, 0.87F, 0.82F,
                0.88F, 0.91F, 0.96F,
                true
        );

        /** 内置艾琳（无外套战术版）剪影色 */
        public static final HorizonPalette AILEEN_NOCOAT_DEFAULT = new HorizonPalette(
                0.18F, 0.20F, 0.25F,
                0.16F, 0.19F, 0.26F,
                0.22F, 0.28F, 0.38F,
                0.95F, 0.86F, 0.81F,
                0.96F, 0.87F, 0.82F,
                0.88F, 0.91F, 0.96F,
                true
        );

        /** 内置沙林（素体测试版）剪影色 */
        public static final HorizonPalette SHALIN_DEFAULT = new HorizonPalette(
                0.98F, 0.91F, 0.86F,
                0.98F, 0.98F, 1.00F,
                0.98F, 0.98F, 1.00F,
                0.98F, 0.91F, 0.86F,
                0.99F, 0.93F, 0.88F,
                0.83F, 0.85F, 0.89F,
                true
        );
    }
}
