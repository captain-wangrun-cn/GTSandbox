package work.wstudio.gtsandbox.client.model;

import net.minecraft.client.resources.language.I18n;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.model.GiantessBoneSlot;
import work.wstudio.gtsandbox.model.GiantessRigProportions;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 单个已烘焙模型的骨架映射与层级结构画像：
 * 供 {@link GiantessDummyModel} 在每帧满帧动画驱动时以 O(1) 速度查表映射任意第三方模型骨骼，
 * 并正确处理「无独立骨盆」「单段手臂/腿部等效 IK 折叠」「父子不嵌套补偿」等异构骨架场景。
 */
public final class SkeletonRigProfile {

    /** GTSandbox 原生 14+11 骨骼的恒等画像（用于内置白模与秦弦精模） */
    public static final SkeletonRigProfile NATIVE_PROFILE = createNativeProfile();

    private final EnumMap<GiantessBoneSlot, String> slotToBoneName;
    private final boolean hasPelvis;
    private final boolean torsoParentedToPelvis;
    private final boolean legsParentedToPelvis;
    private final boolean headParentedToTorso;
    private final boolean leftArmParentedToTorso;
    private final boolean rightArmParentedToTorso;
    private final boolean hasLeftArmLower;
    private final boolean hasRightArmLower;
    private final boolean hasLeftLegLower;
    private final boolean hasRightLegLower;
    private final boolean leftFootParentedToLegLower;
    private final boolean rightFootParentedToLegLower;
    private final int matchedCoreCount;
    private final int matchedSecondaryCount;
    private final ModelAlignmentMetrics alignment;
    private final GiantessRigProportions proportions;
    private final List<String> diagnosticLines;
    private final String shortSummary;

    public SkeletonRigProfile(
            EnumMap<GiantessBoneSlot, String> slotToBoneName,
            boolean hasPelvis,
            boolean torsoParentedToPelvis,
            boolean legsParentedToPelvis,
            boolean headParentedToTorso,
            boolean leftArmParentedToTorso,
            boolean rightArmParentedToTorso,
            boolean hasLeftArmLower,
            boolean hasRightArmLower,
            boolean hasLeftLegLower,
            boolean hasRightLegLower,
            boolean leftFootParentedToLegLower,
            boolean rightFootParentedToLegLower,
            int matchedCoreCount,
            int matchedSecondaryCount,
            ModelAlignmentMetrics alignment,
            GiantessRigProportions proportions,
            List<String> diagnosticLines,
            String shortSummary
    ) {
        this.slotToBoneName = new EnumMap<>(GiantessBoneSlot.class);
        this.slotToBoneName.putAll(slotToBoneName);
        this.hasPelvis = hasPelvis;
        this.torsoParentedToPelvis = torsoParentedToPelvis;
        this.legsParentedToPelvis = legsParentedToPelvis;
        this.headParentedToTorso = headParentedToTorso;
        this.leftArmParentedToTorso = leftArmParentedToTorso;
        this.rightArmParentedToTorso = rightArmParentedToTorso;
        this.hasLeftArmLower = hasLeftArmLower;
        this.hasRightArmLower = hasRightArmLower;
        this.hasLeftLegLower = hasLeftLegLower;
        this.hasRightLegLower = hasRightLegLower;
        this.leftFootParentedToLegLower = leftFootParentedToLegLower;
        this.rightFootParentedToLegLower = rightFootParentedToLegLower;
        this.matchedCoreCount = matchedCoreCount;
        this.matchedSecondaryCount = matchedSecondaryCount;
        this.alignment = alignment;
        this.proportions = proportions;
        this.diagnosticLines = List.copyOf(diagnosticLines);
        this.shortSummary = shortSummary;
    }

    private static SkeletonRigProfile createNativeProfile() {
        EnumMap<GiantessBoneSlot, String> map = new EnumMap<>(GiantessBoneSlot.class);
        for (GiantessBoneSlot slot : GiantessBoneSlot.values()) {
            map.put(slot, slot.canonicalName());
        }
        return new SkeletonRigProfile(
                map,
                true, true, true, true, true, true,
                true, true, true, true,
                true, true,
                14, 13,
                ModelAlignmentMetrics.IDENTITY,
                GiantessRigProportions.STANDARD,
                List.of("原生 GTSandbox 14 核心骨 + 11 次级物理骨（零误差对齐）"),
                "原生 14/14 完整双段 IK"
        );
    }

    @Nullable
    public String getBoneName(GiantessBoneSlot slot) {
        return this.slotToBoneName.get(slot);
    }

    public Map<GiantessBoneSlot, String> getSlotMappings() {
        return Collections.unmodifiableMap(this.slotToBoneName);
    }

    public boolean hasPelvis() {
        return this.hasPelvis;
    }

    public boolean isTorsoParentedToPelvis() {
        return this.torsoParentedToPelvis;
    }

    public boolean areLegsParentedToPelvis() {
        return this.legsParentedToPelvis;
    }

    public boolean isHeadParentedToTorso() {
        return this.headParentedToTorso;
    }

    public boolean isLeftArmParentedToTorso() {
        return this.leftArmParentedToTorso;
    }

    public boolean isRightArmParentedToTorso() {
        return this.rightArmParentedToTorso;
    }

    public boolean hasLeftArmLower() {
        return this.hasLeftArmLower;
    }

    public boolean hasRightArmLower() {
        return this.hasRightArmLower;
    }

    public boolean hasLeftLegLower() {
        return this.hasLeftLegLower;
    }

    public boolean hasRightLegLower() {
        return this.hasRightLegLower;
    }

    public boolean isLeftFootParentedToLegLower() {
        return this.leftFootParentedToLegLower;
    }

    public boolean isRightFootParentedToLegLower() {
        return this.rightFootParentedToLegLower;
    }

    public int getMatchedCoreCount() {
        return this.matchedCoreCount;
    }

    public int getMatchedSecondaryCount() {
        return this.matchedSecondaryCount;
    }

    public ModelAlignmentMetrics getAlignment() {
        return this.alignment;
    }

    public GiantessRigProportions getProportions() {
        return this.proportions;
    }

    public List<String> getDiagnosticLines() {
        if (this == NATIVE_PROFILE) {
            return List.of(I18n.get("gtsandbox.diag.native_line"));
        }
        return this.diagnosticLines;
    }

    public String getShortSummary() {
        if (this == NATIVE_PROFILE) {
            return I18n.get("gtsandbox.diag.native_summary");
        }
        return this.shortSummary;
    }
}
