package work.wstudio.gtsandbox.client.model;

import net.minecraft.client.resources.language.I18n;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.cache.object.GeoCube;
import software.bernie.geckolib.cache.object.GeoQuad;
import software.bernie.geckolib.cache.object.GeoVertex;

import work.wstudio.gtsandbox.model.BakedBoneObb;
import work.wstudio.gtsandbox.model.GiantessBoneSlot;
import work.wstudio.gtsandbox.model.GiantessRigProportions;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 第三方 Bedrock / 车万女仆（TLM）/ 开源 YSM 模型的自动骨架映射与 OBB 严格对齐分析器：
 * <ol>
 *   <li>四级骨骼解析：显式 {@code model.json} 映射 -> 精确/规范化词典 -> 父子层级细分探测 -> 几何启发式校验；</li>
 *   <li>自动识别单段肢体（仅 {@code LeftArm}/{@code LeftLeg}）与双段肢体（含肘/膝二级骨骼），
 *       供渲染层应用等效 2-Bone IK 方向补偿；</li>
 *   <li>遍历整棵 {@link BakedGeoModel} 并施加静态关节矩阵，精准测得脚底 {@code minY} 与头顶 {@code headTopY}，
 *       自动算出 {@link ModelAlignmentMetrics} 使外置模型与 12 块 3D OBB 刚体严丝合缝贴地且等高对齐。</li>
 * </ol>
 */
public final class SkeletonBoneMapper {

    /**
     * 来自 model.json 的可选手动对齐覆写项。
     */
    public record AlignmentOverride(
            boolean autoNormalize,
            @Nullable Float scaleOverride,
            float yOffsetPx,
            boolean forwardFlip180
    ) {
        public static final AlignmentOverride DEFAULT = new AlignmentOverride(true, null, 0.0F, false);
    }

    // 规范化骨骼别名词典（key 已做小写 + 去符号清洗，按优先级排列）
    private static final EnumMap<GiantessBoneSlot, String[]> ALIASES = buildAliases();

    private SkeletonBoneMapper() {
    }

    private static EnumMap<GiantessBoneSlot, String[]> buildAliases() {
        EnumMap<GiantessBoneSlot, String[]> map = new EnumMap<>(GiantessBoneSlot.class);

        map.put(GiantessBoneSlot.ROOT, new String[]{
                "root", "mroot", "guiroot", "bodyroot", "modelroot", "entity", "main", "base", "maid", "model"
        });
        map.put(GiantessBoneSlot.PELVIS, new String[]{
                "pelvis", "hips", "hip", "waist", "waistbase", "allbody", "mallbody", "lowerbody", "bodybase", "center", "cog"
        });
        map.put(GiantessBoneSlot.TORSO, new String[]{
                "torso", "upbody", "upperbody", "mupperbody", "chest", "spine", "trunk", "body"
        });
        map.put(GiantessBoneSlot.HEAD, new String[]{
                "head", "headbase", "headall", "neck", "face"
        });

        map.put(GiantessBoneSlot.LEFT_ARM_UPPER, new String[]{
                "leftarmupper", "upperleftarm", "leftupperarm", "armleftupper", "armlupper",
                "leftarm", "armleft", "larm", "arml", "leftshoulder", "shoulderl", "leftarmall", "leftarm1"
        });
        map.put(GiantessBoneSlot.LEFT_ARM_LOWER, new String[]{
                "leftarmlower", "lowerleftarm", "leftlowerarm", "leftforearm", "forearmleft",
                "forearml", "lforearm", "armleftlower", "armllower", "leftarm2", "armleft2", "leftelbow", "lefthand"
        });
        map.put(GiantessBoneSlot.LEFT_GRAB_ANCHOR, new String[]{
                "leftgrabanchor", "leftitem", "itemleft", "lefthandlocator", "handleft", "lhand", "lefthand"
        });

        map.put(GiantessBoneSlot.RIGHT_ARM_UPPER, new String[]{
                "rightarmupper", "upperrightarm", "rightupperarm", "armrightupper", "armrupper",
                "rightarm", "armright", "rarm", "armr", "rightshoulder", "shoulderr", "rightarmall", "rightarm1"
        });
        map.put(GiantessBoneSlot.RIGHT_ARM_LOWER, new String[]{
                "rightarmlower", "lowerrightarm", "rightlowerarm", "rightforearm", "forearmright",
                "forearmr", "rforearm", "armrightlower", "armrlower", "rightarm2", "armright2", "rightelbow", "righthand"
        });
        map.put(GiantessBoneSlot.RIGHT_GRAB_ANCHOR, new String[]{
                "rightgrabanchor", "rightitem", "itemright", "righthandlocator", "handright", "rhand", "righthand"
        });

        map.put(GiantessBoneSlot.LEFT_LEG_UPPER, new String[]{
                "leftlegupper", "upperleftleg", "leftupperleg", "leftthigh", "thighleft", "thighl",
                "leftleg", "legleft", "lleg", "legl", "leftlegall", "leftleg1"
        });
        map.put(GiantessBoneSlot.LEFT_LEG_LOWER, new String[]{
                "leftleglower", "lowerleftleg", "leftlowerleg", "leftshin", "shinleft", "leftcalf",
                "legleftlower", "legllower", "leftleg2", "legleft2", "leftknee"
        });

        map.put(GiantessBoneSlot.RIGHT_LEG_UPPER, new String[]{
                "rightlegupper", "upperrightleg", "rightupperleg", "rightthigh", "thighright", "thighr",
                "rightleg", "legright", "rleg", "legr", "rightlegall", "rightleg1"
        });
        map.put(GiantessBoneSlot.RIGHT_LEG_LOWER, new String[]{
                "rightleglower", "lowerrightleg", "rightlowerleg", "rightshin", "shinright", "rightcalf",
                "legrightlower", "legrlower", "rightleg2", "legright2", "rightknee"
        });

        map.put(GiantessBoneSlot.LEFT_FOOT, new String[]{
                "leftfoot", "footleft", "lfoot", "footl", "leftshoe", "shoeleft", "leftboot", "leftankle"
        });
        map.put(GiantessBoneSlot.RIGHT_FOOT, new String[]{
                "rightfoot", "footright", "rfoot", "footr", "rightshoe", "shoeright", "rightboot", "rightankle"
        });

        // 可选次级物理槽位（兼容秦弦规范、车万女仆与开源动漫模型常见命名）
        map.put(GiantessBoneSlot.EYELIDS, new String[]{
                "eyelids", "eyelid", "blink", "eyeclose", "closedeyes", "eyesclosed"
        });
        map.put(GiantessBoneSlot.SKIRT_FRONT, new String[]{
                "skirtfront", "frontskirt", "skirtf", "skirt"
        });
        map.put(GiantessBoneSlot.SKIRT_BACK, new String[]{
                "skirtback", "backskirt", "skirtb"
        });
        map.put(GiantessBoneSlot.SKIRT_LEFT, new String[]{
                "skirtleft", "leftskirt", "skirtl"
        });
        map.put(GiantessBoneSlot.SKIRT_RIGHT, new String[]{
                "skirtright", "rightskirt", "skirtr"
        });
        map.put(GiantessBoneSlot.HAIR_PONYTAIL, new String[]{
                "hairponytail", "ponytail", "twintail", "twintaill", "lefttwintail", "tailhair"
        });
        map.put(GiantessBoneSlot.AHOGE, new String[]{
                "ahoge", "hairahoge", "daimao", "antenna"
        });
        map.put(GiantessBoneSlot.HAIR_BACK, new String[]{
                "hairback", "backhair", "longhair", "hairb", "hair"
        });
        map.put(GiantessBoneSlot.HAIR_SIDE_LEFT, new String[]{
                "hairsideleft", "sidehairleft", "lefthair", "hairl", "twintailleft"
        });
        map.put(GiantessBoneSlot.HAIR_SIDE_RIGHT, new String[]{
                "hairsideright", "sidehairright", "righthair", "hairr", "twintailright"
        });
        map.put(GiantessBoneSlot.HAIR_BANGS, new String[]{
                "hairbangs", "bangs", "fronthair", "hairfront"
        });
        map.put(GiantessBoneSlot.BREAST, new String[]{
                "breast", "breasts", "chest", "bust", "boob", "boobs", "oppai"
        });
        map.put(GiantessBoneSlot.VULVA, new String[]{
                "vulva", "groin", "crotch", "pelvisdetail"
        });
        map.put(GiantessBoneSlot.VULVA_LEFT, new String[]{
                "vulvaleft", "leftvulva", "labialeft", "leftlabia"
        });
        map.put(GiantessBoneSlot.VULVA_RIGHT, new String[]{
                "vulvaright", "rightvulva", "labiaright", "rightlabia"
        });

        return map;
    }

    /**
     * 分析已烘焙的 {@link BakedGeoModel}，自动生成完整骨架映射与 32px 严格 OBB 对齐度量。
     */
    public static SkeletonRigProfile analyze(
            BakedGeoModel model,
            Map<GiantessBoneSlot, String> explicitOverrides,
            AlignmentOverride alignmentOverride
    ) {
        // 1. 收集模型全部骨骼并建立索引（原名 + 清洗名）
        List<GeoBone> allBones = new ArrayList<>();
        Map<String, GeoBone> byExactName = new HashMap<>();
        Map<String, GeoBone> byLowerName = new HashMap<>();
        Map<String, List<GeoBone>> byCleanedName = new HashMap<>();

        for (GeoBone top : model.topLevelBones()) {
            collectBonesRecursive(top, allBones, byExactName, byLowerName, byCleanedName);
        }

        EnumMap<GiantessBoneSlot, GeoBone> resolved = new EnumMap<>(GiantessBoneSlot.class);
        Set<String> claimedCoreBones = new HashSet<>();

        // 2. 优先级 1：应用 model.json 中作者显式指定的骨骼映射
        if (explicitOverrides != null) {
            for (Map.Entry<GiantessBoneSlot, String> entry : explicitOverrides.entrySet()) {
                GeoBone found = findBoneByName(entry.getValue(), byExactName, byLowerName, byCleanedName);
                if (found != null) {
                    resolved.put(entry.getKey(), found);
                    if (entry.getKey().isCore()) {
                        claimedCoreBones.add(found.getName());
                    }
                }
            }
        }

        // 3. 优先级 2：按词典匹配核心槽位（先躯干/头/上段肢体，再下段肢体，避免上下段冲突）
        GiantessBoneSlot[] coreOrder = {
                GiantessBoneSlot.ROOT,
                GiantessBoneSlot.TORSO,
                GiantessBoneSlot.PELVIS,
                GiantessBoneSlot.HEAD,
                GiantessBoneSlot.LEFT_ARM_UPPER,
                GiantessBoneSlot.RIGHT_ARM_UPPER,
                GiantessBoneSlot.LEFT_LEG_UPPER,
                GiantessBoneSlot.RIGHT_LEG_UPPER,
                GiantessBoneSlot.LEFT_ARM_LOWER,
                GiantessBoneSlot.RIGHT_ARM_LOWER,
                GiantessBoneSlot.LEFT_LEG_LOWER,
                GiantessBoneSlot.RIGHT_LEG_LOWER,
                GiantessBoneSlot.LEFT_GRAB_ANCHOR,
                GiantessBoneSlot.RIGHT_GRAB_ANCHOR
        };
        for (GiantessBoneSlot slot : coreOrder) {
            if (resolved.containsKey(slot)) {
                continue;
            }
            GeoBone matched = matchByAlias(slot, byCleanedName, claimedCoreBones, slot.isCore());
            if (matched != null) {
                resolved.put(slot, matched);
                // 掌心锚点允许复用前臂/手部骨，不阻挡其它核心骨
                if (slot != GiantessBoneSlot.LEFT_GRAB_ANCHOR && slot != GiantessBoneSlot.RIGHT_GRAB_ANCHOR) {
                    claimedCoreBones.add(matched.getName());
                }
            }
        }

        // 4. 优先级 3：层级结构细分探测（例如 LeftArm 下若挂着名为 arm2 / lower / forearm / elbow 的子骨）
        probeLowerLimbChild(resolved, GiantessBoneSlot.LEFT_ARM_UPPER, GiantessBoneSlot.LEFT_ARM_LOWER, claimedCoreBones,
                "lower", "forearm", "elbow", "arm2", "arm_2", "hand", "sleeve");
        probeLowerLimbChild(resolved, GiantessBoneSlot.RIGHT_ARM_UPPER, GiantessBoneSlot.RIGHT_ARM_LOWER, claimedCoreBones,
                "lower", "forearm", "elbow", "arm2", "arm_2", "hand", "sleeve");
        probeLowerLimbChild(resolved, GiantessBoneSlot.LEFT_LEG_UPPER, GiantessBoneSlot.LEFT_LEG_LOWER, claimedCoreBones,
                "lower", "shin", "calf", "knee", "leg2", "leg_2");
        probeLowerLimbChild(resolved, GiantessBoneSlot.RIGHT_LEG_UPPER, GiantessBoneSlot.RIGHT_LEG_LOWER, claimedCoreBones,
                "lower", "shin", "calf", "knee", "leg2", "leg_2");

        // 优先匹配独立脚掌/鞋子子骨（供踝关节水平贴地补偿使用）；
        // 仅当某条腿既无真正小腿骨、又存在 foot 子骨时，才由小腿槽位兜底接管并保持脚掌槽位为空
        probeFootChild(resolved, GiantessBoneSlot.LEFT_LEG_LOWER, GiantessBoneSlot.LEFT_LEG_UPPER,
                GiantessBoneSlot.LEFT_FOOT, claimedCoreBones);
        probeFootChild(resolved, GiantessBoneSlot.RIGHT_LEG_LOWER, GiantessBoneSlot.RIGHT_LEG_UPPER,
                GiantessBoneSlot.RIGHT_FOOT, claimedCoreBones);

        if (!resolved.containsKey(GiantessBoneSlot.LEFT_LEG_LOWER)) {
            GeoBone fallbackFoot = resolved.remove(GiantessBoneSlot.LEFT_FOOT);
            if (fallbackFoot != null) {
                resolved.put(GiantessBoneSlot.LEFT_LEG_LOWER, fallbackFoot);
            } else {
                probeLowerLimbChild(resolved, GiantessBoneSlot.LEFT_LEG_UPPER, GiantessBoneSlot.LEFT_LEG_LOWER,
                        claimedCoreBones, "foot", "shoe", "boot");
            }
        }
        if (!resolved.containsKey(GiantessBoneSlot.RIGHT_LEG_LOWER)) {
            GeoBone fallbackFoot = resolved.remove(GiantessBoneSlot.RIGHT_FOOT);
            if (fallbackFoot != null) {
                resolved.put(GiantessBoneSlot.RIGHT_LEG_LOWER, fallbackFoot);
            } else {
                probeLowerLimbChild(resolved, GiantessBoneSlot.RIGHT_LEG_UPPER, GiantessBoneSlot.RIGHT_LEG_LOWER,
                        claimedCoreBones, "foot", "shoe", "boot");
            }
        }

        // 避免上段与下段误指同一根骨（比如单段手臂同时命中），并防止脚掌与小腿指向同一骨
        deduplicateSegmentPair(resolved, GiantessBoneSlot.LEFT_ARM_UPPER, GiantessBoneSlot.LEFT_ARM_LOWER);
        deduplicateSegmentPair(resolved, GiantessBoneSlot.RIGHT_ARM_UPPER, GiantessBoneSlot.RIGHT_ARM_LOWER);
        deduplicateSegmentPair(resolved, GiantessBoneSlot.LEFT_LEG_UPPER, GiantessBoneSlot.LEFT_LEG_LOWER);
        deduplicateSegmentPair(resolved, GiantessBoneSlot.RIGHT_LEG_UPPER, GiantessBoneSlot.RIGHT_LEG_LOWER);
        deduplicateSegmentPair(resolved, GiantessBoneSlot.LEFT_LEG_LOWER, GiantessBoneSlot.LEFT_FOOT);
        deduplicateSegmentPair(resolved, GiantessBoneSlot.RIGHT_LEG_LOWER, GiantessBoneSlot.RIGHT_FOOT);
        deduplicateSegmentPair(resolved, GiantessBoneSlot.LEFT_LEG_UPPER, GiantessBoneSlot.LEFT_FOOT);
        deduplicateSegmentPair(resolved, GiantessBoneSlot.RIGHT_LEG_UPPER, GiantessBoneSlot.RIGHT_FOOT);

        // 避免 pelvis 和 torso 误指同一根骨
        if (resolved.get(GiantessBoneSlot.PELVIS) != null
                && resolved.get(GiantessBoneSlot.PELVIS) == resolved.get(GiantessBoneSlot.TORSO)) {
            resolved.remove(GiantessBoneSlot.PELVIS);
        }

        // YSM 常见双层躯干拓扑兼容：若 UpperBody/Torso 命中了 TORSO 且其父骨是 Body/Waist（位于骨盆高度且未占用），
        // 自动将该父骨识别为 PELVIS（例如 AllBody -> Body(pivot 12) -> UpperBody + LeftLeg + RightLeg）
        if (!resolved.containsKey(GiantessBoneSlot.PELVIS) && resolved.containsKey(GiantessBoneSlot.TORSO)) {
            GeoBone torsoParent = resolved.get(GiantessBoneSlot.TORSO).getParent();
            if (torsoParent != null
                    && !claimedCoreBones.contains(torsoParent.getName())
                    && !isAuxiliaryLocatorBone(torsoParent.getName())) {
                String parentClean = cleanName(torsoParent.getName());
                boolean nameLooksPelvis = "body".equals(parentClean)
                        || "waist".equals(parentClean)
                        || "hips".equals(parentClean)
                        || "pelvis".equals(parentClean);
                GeoBone lLeg = resolved.get(GiantessBoneSlot.LEFT_LEG_UPPER);
                GeoBone rLeg = resolved.get(GiantessBoneSlot.RIGHT_LEG_UPPER);
                boolean carriesLegs = (lLeg != null && isDescendantOf(lLeg, torsoParent))
                        || (rLeg != null && isDescendantOf(rLeg, torsoParent));
                if (nameLooksPelvis || carriesLegs) {
                    resolved.put(GiantessBoneSlot.PELVIS, torsoParent);
                    claimedCoreBones.add(torsoParent.getName());
                }
            }
        }

        // 5. 匹配可选次级物理槽位（发丝/裙摆/眼睑）
        Set<String> claimedSecondary = new HashSet<>(claimedCoreBones);
        for (GiantessBoneSlot slot : GiantessBoneSlot.values()) {
            if (slot.isCore() || resolved.containsKey(slot)) {
                continue;
            }
            GeoBone matched = matchByAlias(slot, byCleanedName, claimedSecondary, true);
            if (matched != null) {
                resolved.put(slot, matched);
                claimedSecondary.add(matched.getName());
            }
        }

        // 6. 分析真实父子层级拓扑关系
        GeoBone pelvis = resolved.get(GiantessBoneSlot.PELVIS);
        GeoBone torso = resolved.get(GiantessBoneSlot.TORSO);
        GeoBone head = resolved.get(GiantessBoneSlot.HEAD);
        GeoBone lArmUp = resolved.get(GiantessBoneSlot.LEFT_ARM_UPPER);
        GeoBone rArmUp = resolved.get(GiantessBoneSlot.RIGHT_ARM_UPPER);
        GeoBone lLegUp = resolved.get(GiantessBoneSlot.LEFT_LEG_UPPER);
        GeoBone rLegUp = resolved.get(GiantessBoneSlot.RIGHT_LEG_UPPER);

        boolean hasPelvis = pelvis != null;
        boolean torsoParentedToPelvis = hasPelvis && torso != null && isDescendantOf(torso, pelvis);
        boolean legsParentedToPelvis = hasPelvis
                && (lLegUp == null || isDescendantOf(lLegUp, pelvis))
                && (rLegUp == null || isDescendantOf(rLegUp, pelvis));
        boolean headParentedToTorso = torso != null && head != null && isDescendantOf(head, torso);
        boolean leftArmParentedToTorso = torso != null && lArmUp != null && isDescendantOf(lArmUp, torso);
        boolean rightArmParentedToTorso = torso != null && rArmUp != null && isDescendantOf(rArmUp, torso);

        boolean hasLeftArmLower = resolved.containsKey(GiantessBoneSlot.LEFT_ARM_LOWER);
        boolean hasRightArmLower = resolved.containsKey(GiantessBoneSlot.RIGHT_ARM_LOWER);
        boolean hasLeftLegLower = resolved.containsKey(GiantessBoneSlot.LEFT_LEG_LOWER);
        boolean hasRightLegLower = resolved.containsKey(GiantessBoneSlot.RIGHT_LEG_LOWER);
        GeoBone lLegLow = resolved.get(GiantessBoneSlot.LEFT_LEG_LOWER);
        GeoBone rLegLow = resolved.get(GiantessBoneSlot.RIGHT_LEG_LOWER);
        GeoBone lFoot = resolved.get(GiantessBoneSlot.LEFT_FOOT);
        GeoBone rFoot = resolved.get(GiantessBoneSlot.RIGHT_FOOT);
        boolean leftFootParentedToLegLower = lLegLow != null && lFoot != null && isDescendantOf(lFoot, lLegLow);
        boolean rightFootParentedToLegLower = rLegLow != null && rFoot != null && isDescendantOf(rFoot, rLegLow);

        // 7. 测量模型真实静态几何包络（像素单位）并计算 32px OBB 严格对齐与 12 块精确解剖比例
        MeasuredGeometry measured = measureGeometryAndProportions(model, resolved, alignmentOverride);
        ModelAlignmentMetrics alignment = measured.alignment;
        GiantessRigProportions proportions = measured.proportions;

        // 8. 整理槽位名映射与中文诊断报告
        EnumMap<GiantessBoneSlot, String> slotToName = new EnumMap<>(GiantessBoneSlot.class);
        int coreCount = 0;
        int secondaryCount = 0;
        for (Map.Entry<GiantessBoneSlot, GeoBone> entry : resolved.entrySet()) {
            slotToName.put(entry.getKey(), entry.getValue().getName());
            if (entry.getKey().isCore()) {
                coreCount++;
            } else {
                secondaryCount++;
            }
        }

        List<String> diagnostics = buildDiagnostics(
                slotToName, coreCount, secondaryCount, allBones.size(),
                hasPelvis, legsParentedToPelvis,
                hasLeftArmLower, hasRightArmLower, hasLeftLegLower, hasRightLegLower,
                alignment, proportions
        );

        String limbMode = I18n.get(
                (hasLeftArmLower && hasRightArmLower && hasLeftLegLower && hasRightLegLower)
                        ? "gtsandbox.diag.two_bone_ik"
                        : "gtsandbox.diag.single_ik");
        String shortSummary = I18n.get(
                "gtsandbox.diag.short_summary",
                String.valueOf(coreCount),
                limbMode,
                String.format(Locale.ROOT, "%.1f", alignment.measuredHeightPx()),
                String.format(Locale.ROOT, "%.2f", alignment.visualScale()),
                String.valueOf(proportions.bakedObbs().size()));

        return new SkeletonRigProfile(
                slotToName,
                hasPelvis,
                torsoParentedToPelvis,
                legsParentedToPelvis,
                headParentedToTorso,
                leftArmParentedToTorso,
                rightArmParentedToTorso,
                hasLeftArmLower,
                hasRightArmLower,
                hasLeftLegLower,
                hasRightLegLower,
                leftFootParentedToLegLower,
                rightFootParentedToLegLower,
                coreCount,
                secondaryCount,
                alignment,
                proportions,
                diagnostics,
                shortSummary
        );
    }

    private static void collectBonesRecursive(
            GeoBone bone,
            List<GeoBone> allBones,
            Map<String, GeoBone> byExactName,
            Map<String, GeoBone> byLowerName,
            Map<String, List<GeoBone>> byCleanedName
    ) {
        // 过滤 YSM 变身替身骨（如 FOX 子树下的 AllBody2 / UpBody2 / Head2）以及隐藏骨
        if (bone.isHidden() || Boolean.TRUE.equals(bone.shouldNeverRender())) {
            return;
        }
        allBones.add(bone);
        String name = bone.getName();
        byExactName.putIfAbsent(name, bone);
        byLowerName.putIfAbsent(name.toLowerCase(Locale.ROOT), bone);
        String cleaned = cleanName(name);
        byCleanedName.computeIfAbsent(cleaned, k -> new ArrayList<>()).add(bone);

        for (GeoBone child : bone.getChildBones()) {
            collectBonesRecursive(child, allBones, byExactName, byLowerName, byCleanedName);
        }
    }

    @Nullable
    private static GeoBone findBoneByName(
            @Nullable String target,
            Map<String, GeoBone> byExactName,
            Map<String, GeoBone> byLowerName,
            Map<String, List<GeoBone>> byCleanedName
    ) {
        if (target == null || target.isBlank()) {
            return null;
        }
        GeoBone exact = byExactName.get(target);
        if (exact != null) {
            return exact;
        }
        GeoBone lower = byLowerName.get(target.toLowerCase(Locale.ROOT));
        if (lower != null) {
            return lower;
        }
        List<GeoBone> cleanedList = byCleanedName.get(cleanName(target));
        return cleanedList != null && !cleanedList.isEmpty() ? cleanedList.get(0) : null;
    }

    @Nullable
    private static GeoBone matchByAlias(
            GiantessBoneSlot slot,
            Map<String, List<GeoBone>> byCleanedName,
            Set<String> claimed,
            boolean skipClaimed
    ) {
        String[] aliases = ALIASES.get(slot);
        if (aliases == null) {
            return null;
        }
        // 第一轮：精确清洗名命中（锚点槽位允许定位骨，其余槽位跳过纯定位/盔甲辅助骨）
        boolean allowLocator = (slot == GiantessBoneSlot.LEFT_GRAB_ANCHOR || slot == GiantessBoneSlot.RIGHT_GRAB_ANCHOR);
        for (String alias : aliases) {
            List<GeoBone> candidates = byCleanedName.get(alias);
            if (candidates == null) {
                continue;
            }
            for (GeoBone bone : candidates) {
                if (!allowLocator && isAuxiliaryLocatorBone(bone.getName())) {
                    continue;
                }
                if (!skipClaimed || !claimed.contains(bone.getName())) {
                    return bone;
                }
            }
        }
        // 第二轮：温和子串匹配（仅限长度 >= 5 的明确词，避免误伤）
        for (String alias : aliases) {
            if (alias.length() < 5) {
                continue;
            }
            for (Map.Entry<String, List<GeoBone>> entry : byCleanedName.entrySet()) {
                if (!entry.getKey().contains(alias)) {
                    continue;
                }
                for (GeoBone bone : entry.getValue()) {
                    if (!allowLocator && isAuxiliaryLocatorBone(bone.getName())) {
                        continue;
                    }
                    if (!skipClaimed || !claimed.contains(bone.getName())) {
                        return bone;
                    }
                }
            }
        }
        return null;
    }

    /**
     * 过滤 YSM / Bedrock 常见纯定位与盔甲挂载空骨，防止误把 HeadLocator / ViewLocator / ArmorSlot 认作实体主骨。
     */
    private static boolean isAuxiliaryLocatorBone(String boneName) {
        String c = cleanName(boneName);
        return c.contains("locator")
                || c.contains("camera")
                || c.contains("view")
                || c.contains("elytra")
                || c.contains("armor")
                || c.contains("helmet")
                || c.contains("chestplate")
                || c.contains("leggings")
                || c.contains("boots")
                || c.contains("cape")
                || c.contains("cloak")
                || c.contains("parrot")
                || c.contains("shoulderentity")
                || c.contains("nametag");
    }

    private static void probeLowerLimbChild(
            EnumMap<GiantessBoneSlot, GeoBone> resolved,
            GiantessBoneSlot upperSlot,
            GiantessBoneSlot lowerSlot,
            Set<String> claimed,
            String... keywords
    ) {
        if (resolved.containsKey(lowerSlot)) {
            return;
        }
        GeoBone upper = resolved.get(upperSlot);
        if (upper == null || upper.getChildBones().isEmpty()) {
            return;
        }
        for (GeoBone child : upper.getChildBones()) {
            if (claimed.contains(child.getName())) {
                continue;
            }
            String cleaned = cleanName(child.getName());
            for (String kw : keywords) {
                if (cleaned.contains(kw)) {
                    // 下段肢体枢轴必须位于上段枢轴下方（至少 1.5 像素），避免把肩甲/袖饰当成前臂
                    if (child.getPivotY() <= upper.getPivotY() - 1.5F) {
                        resolved.put(lowerSlot, child);
                        claimed.add(child.getName());
                        return;
                    }
                }
            }
        }
    }

    /**
     * 在小腿（或大腿）子骨中探测独立脚掌/鞋子骨骼，供踝关节水平贴地补偿精确驱动。
     */
    private static void probeFootChild(
            EnumMap<GiantessBoneSlot, GeoBone> resolved,
            GiantessBoneSlot legLowerSlot,
            GiantessBoneSlot legUpperSlot,
            GiantessBoneSlot footSlot,
            Set<String> claimed
    ) {
        if (resolved.containsKey(footSlot)) {
            return;
        }
        GeoBone parent = resolved.get(legLowerSlot);
        if (parent == null) {
            parent = resolved.get(legUpperSlot);
        }
        if (parent == null || parent.getChildBones().isEmpty()) {
            return;
        }
        for (GeoBone child : parent.getChildBones()) {
            if (claimed.contains(child.getName()) || isAuxiliaryLocatorBone(child.getName())) {
                continue;
            }
            String cleaned = cleanName(child.getName());
            if ((cleaned.contains("foot") || cleaned.contains("shoe") || cleaned.contains("boot")
                    || cleaned.contains("ankle") || cleaned.contains("heel"))
                    && child.getPivotY() <= parent.getPivotY() + 0.5F) {
                resolved.put(footSlot, child);
                claimed.add(child.getName());
                return;
            }
        }
    }

    private static void deduplicateSegmentPair(
            EnumMap<GiantessBoneSlot, GeoBone> resolved,
            GiantessBoneSlot upperSlot,
            GiantessBoneSlot lowerSlot
    ) {
        GeoBone upper = resolved.get(upperSlot);
        GeoBone lower = resolved.get(lowerSlot);
        if (upper != null && lower != null && upper == lower) {
            resolved.remove(lowerSlot);
        }
    }

    private static boolean isDescendantOf(GeoBone node, GeoBone ancestor) {
        GeoBone cur = node.getParent();
        while (cur != null) {
            if (cur == ancestor) {
                return true;
            }
            cur = cur.getParent();
        }
        return false;
    }

    private record MeasuredGeometry(
            ModelAlignmentMetrics alignment,
            GiantessRigProportions proportions
    ) {
    }

    private enum RegionTag {
        NONE,
        TORSO,
        HEAD,
        LEFT_ARM_UPPER,
        LEFT_ARM_LOWER,
        RIGHT_ARM_UPPER,
        RIGHT_ARM_LOWER,
        LEFT_LEG_UPPER,
        LEFT_LEG_LOWER,
        LEFT_FOOT,
        RIGHT_LEG_UPPER,
        RIGHT_LEG_LOWER,
        RIGHT_FOOT,
        IGNORED_DECOR
    }

    /**
     * 遍历所有静态骨骼与立方体顶点，同步测出 32px 视觉归一化对齐参数与 12~14 块真·模型轮廓贴合 OBB 解剖比例：
     * - 测量四肢包络时采用「四肢零旋转归正空间」（与渲染层绝对 IK 旋转 100% 同构），彻底消除 A-Pose 导致的 2 倍碰撞箱膨胀；
     * - 将独立脚掌/鞋子（Foot/Shoe）从小腿柱体中剥离，单独构建贴地脚掌 OBB，彻底消除小腿前方凸出空框！
     */
    private static MeasuredGeometry measureGeometryAndProportions(
            BakedGeoModel model,
            EnumMap<GiantessBoneSlot, GeoBone> resolved,
            AlignmentOverride override
    ) {
        Map<GeoBone, GiantessBoneSlot> boneToCoreSlot = new HashMap<>();
        for (Map.Entry<GiantessBoneSlot, GeoBone> e : resolved.entrySet()) {
            GiantessBoneSlot slot = e.getKey();
            if (slot.isCore() || slot == GiantessBoneSlot.LEFT_FOOT || slot == GiantessBoneSlot.RIGHT_FOOT) {
                boneToCoreSlot.putIfAbsent(e.getValue(), slot);
            }
        }

        EnumMap<GiantessBoneSlot, Vector3f> worldPivotsPx = new EnumMap<>(GiantessBoneSlot.class);
        Box3 totalBox = new Box3();
        Box3 headDirectBox = new Box3();
        Box3 torsoBox = new Box3();
        Box3 lArmUpBox = new Box3();
        Box3 lArmLowBox = new Box3();
        Box3 rArmUpBox = new Box3();
        Box3 rArmLowBox = new Box3();
        Box3 lLegUpBox = new Box3();
        Box3 lLegLowBox = new Box3();
        Box3 lFootBox = new Box3();
        Box3 rLegUpBox = new Box3();
        Box3 rLegLowBox = new Box3();
        Box3 rFootBox = new Box3();
        Box3 allLegBox = new Box3();

        Matrix4f identity = new Matrix4f();
        for (GeoBone top : model.topLevelBones()) {
            measureBoneRecursive(
                    top, identity, RegionTag.NONE,
                    resolved, boneToCoreSlot, worldPivotsPx,
                    totalBox, headDirectBox, torsoBox,
                    lArmUpBox, lArmLowBox, rArmUpBox, rArmLowBox,
                    lLegUpBox, lLegLowBox, lFootBox,
                    rLegUpBox, rLegLowBox, rFootBox, allLegBox
            );
        }

        // 1. 计算脚底 minY 与有效站立身高，得到视觉归一化缩放 visualScale 与脚底贴地偏移 yOffsetBlocks
        float minYPx = allLegBox.hasData ? allLegBox.minY : (totalBox.hasData ? totalBox.minY : 0.0F);
        float totalMaxYPx = totalBox.hasData ? totalBox.maxY : ModelAlignmentMetrics.STANDARD_HEIGHT_PX;

        GeoBone headBone = resolved.get(GiantessBoneSlot.HEAD);
        float effectiveMaxYPx = totalMaxYPx;
        if (headDirectBox.hasData && headDirectBox.maxY > minYPx + 10.0F && headBone != null) {
            Vector3f headPivot = worldPivotsPx.get(GiantessBoneSlot.HEAD);
            float headPivY = headPivot != null ? headPivot.y : headBone.getPivotY();
            effectiveMaxYPx = Math.min(totalMaxYPx, Math.max(headDirectBox.maxY, headPivY + 6.5F));
        }
        float measuredHeightPx = Math.max(8.0F, effectiveMaxYPx - minYPx);

        float visualScale;
        if (override.scaleOverride() != null && override.scaleOverride() > 0.05F) {
            visualScale = Mth.clamp(override.scaleOverride(), 0.25F, 4.0F);
        } else if (override.autoNormalize()) {
            if (Math.abs(measuredHeightPx - ModelAlignmentMetrics.STANDARD_HEIGHT_PX) <= 0.8F) {
                visualScale = 1.0F;
            } else {
                visualScale = Mth.clamp(
                        ModelAlignmentMetrics.STANDARD_HEIGHT_PX / measuredHeightPx,
                        ModelAlignmentMetrics.MIN_AUTO_SCALE,
                        ModelAlignmentMetrics.MAX_AUTO_SCALE
                );
            }
        } else {
            visualScale = 1.0F;
        }

        float autoFootFixPx = override.autoNormalize() ? (-minYPx * visualScale) : 0.0F;
        float totalYOffsetPx = autoFootFixPx + override.yOffsetPx();
        if (Math.abs(totalYOffsetPx) <= 0.15F) {
            totalYOffsetPx = 0.0F;
        }
        float yOffsetBlocks = totalYOffsetPx / 16.0F;
        float zSign = override.forwardFlip180() ? -1.0F : 1.0F;

        // 2. 将归正后的实测关节枢轴与各部位三维包络统一变换到 GTSandbox 32px 碰撞空间
        Vector3f pPelvis = worldPivotsPx.get(GiantessBoneSlot.PELVIS);
        Vector3f pTorso = worldPivotsPx.get(GiantessBoneSlot.TORSO);
        Vector3f pHead = worldPivotsPx.get(GiantessBoneSlot.HEAD);
        Vector3f pLArmUp = worldPivotsPx.get(GiantessBoneSlot.LEFT_ARM_UPPER);
        Vector3f pLArmLow = worldPivotsPx.get(GiantessBoneSlot.LEFT_ARM_LOWER);
        Vector3f pRArmUp = worldPivotsPx.get(GiantessBoneSlot.RIGHT_ARM_UPPER);
        Vector3f pRArmLow = worldPivotsPx.get(GiantessBoneSlot.RIGHT_ARM_LOWER);
        Vector3f pLLegUp = worldPivotsPx.get(GiantessBoneSlot.LEFT_LEG_UPPER);
        Vector3f pLLegLow = worldPivotsPx.get(GiantessBoneSlot.LEFT_LEG_LOWER);
        Vector3f pRLegUp = worldPivotsPx.get(GiantessBoneSlot.RIGHT_LEG_UPPER);
        Vector3f pRLegLow = worldPivotsPx.get(GiantessBoneSlot.RIGHT_LEG_LOWER);
        GeoBone lLegLowBone = resolved.get(GiantessBoneSlot.LEFT_LEG_LOWER);
        GeoBone rLegLowBone = resolved.get(GiantessBoneSlot.RIGHT_LEG_LOWER);
        GeoBone lFootBone = resolved.get(GiantessBoneSlot.LEFT_FOOT);
        GeoBone rFootBone = resolved.get(GiantessBoneSlot.RIGHT_FOOT);
        Vector3f pLFoot = (lLegLowBone != null && lFootBone != null && isDescendantOf(lFootBone, lLegLowBone))
                ? worldPivotsPx.get(GiantessBoneSlot.LEFT_FOOT)
                : null;
        Vector3f pRFoot = (rLegLowBone != null && rFootBone != null && isDescendantOf(rFootBone, rLegLowBone))
                ? worldPivotsPx.get(GiantessBoneSlot.RIGHT_FOOT)
                : null;

        // 2a. 双腿与髋关节（纯大腿柱 + 纯小腿柱，排除鞋尖干扰！）
        float hipX = averageAbsX(pLLegUp, pRLegUp, visualScale, GiantessRigProportions.STANDARD.hipX());
        float hipY = averageY(pLLegUp, pRLegUp, visualScale, totalYOffsetPx, GiantessRigProportions.STANDARD.hipY());
        float hipZ = averageZ(pLLegUp, pRLegUp, visualScale, zSign, 0.0F);

        float kneeY = (pLLegLow != null || pRLegLow != null)
                ? averageY(pLLegLow, pRLegLow, visualScale, totalYOffsetPx, hipY * 0.5F)
                : hipY * 0.5F;
        kneeY = Mth.clamp(kneeY, hipY * 0.25F, hipY * 0.80F);
        float legUpperLen = Math.max(2.2F, hipY - kneeY);
        float legLowerLen = Math.max(2.2F, kneeY);

        float legUpperHalfW = measureSymBoxHalfW(lLegUpBox, rLegUpBox, visualScale,
                GiantessRigProportions.STANDARD.legUpperHalfW());
        float legUpperHalfD = measureSymBoxHalfD(lLegUpBox, rLegUpBox, visualScale, legUpperHalfW);
        float legLowerHalfW = measureSymBoxHalfW(lLegLowBox, rLegLowBox, visualScale, legUpperHalfW * 0.94F);
        float legLowerHalfD = measureSymBoxHalfD(lLegLowBox, rLegLowBox, visualScale, legLowerHalfW);

        // 腿柱相对髋枢轴的真实横向偏移与小腿前后偏移
        float legCenterAbsX = measureSymCenterAbsX(lLegUpBox, rLegUpBox, visualScale, hipX);
        float legCenterOutX = legCenterAbsX - hipX;
        float legLowerCenterZ = measureSymCenterZ(lLegLowBox, rLegLowBox, visualScale, zSign, hipZ);
        float legLowerOffsetZ = legLowerCenterZ - hipZ;

        // 独立脚掌/鞋子 OBB（仅当模型存在独立 Foot 子骨且有实体立方体时启用）
        boolean hasFootObb = lFootBox.hasData || rFootBox.hasData;
        float footHalfW = GiantessRigProportions.STANDARD.footHalfW();
        float footHalfH = GiantessRigProportions.STANDARD.footHalfH();
        float footHalfD = GiantessRigProportions.STANDARD.footHalfD();
        float footOffsetZ = GiantessRigProportions.STANDARD.footOffsetZ();
        if (hasFootObb) {
            footHalfW = measureSymBoxHalfW(lFootBox, rFootBox, visualScale, legLowerHalfW * 1.05F);
            footHalfD = measureSymBoxHalfD(lFootBox, rFootBox, visualScale, legLowerHalfD * 1.25F);
            float fMinY = Float.POSITIVE_INFINITY;
            float fMaxY = Float.NEGATIVE_INFINITY;
            if (lFootBox.hasData) {
                fMinY = Math.min(fMinY, lFootBox.minY * visualScale + totalYOffsetPx);
                fMaxY = Math.max(fMaxY, lFootBox.maxY * visualScale + totalYOffsetPx);
            }
            if (rFootBox.hasData) {
                fMinY = Math.min(fMinY, rFootBox.minY * visualScale + totalYOffsetPx);
                fMaxY = Math.max(fMaxY, rFootBox.maxY * visualScale + totalYOffsetPx);
            }
            footHalfH = (Float.isFinite(fMinY) && Float.isFinite(fMaxY) && fMaxY > fMinY)
                    ? Mth.clamp((fMaxY - fMinY) * 0.5F, 0.75F, 3.2F)
                    : 1.4F;
            float footCenterZ = measureSymCenterZ(lFootBox, rFootBox, visualScale, zSign, hipZ);
            footOffsetZ = footCenterZ - hipZ;
        }

        // 2b. 头部与颈部枢轴
        float neckY = pHead != null
                ? (pHead.y * visualScale + totalYOffsetPx)
                : GiantessRigProportions.STANDARD.neckY();
        float neckZ = pHead != null ? (pHead.z * visualScale * zSign) : 0.0F;

        float headHalfW = GiantessRigProportions.STANDARD.headHalfW();
        float headHalfH = GiantessRigProportions.STANDARD.headHalfH();
        float headHalfD = GiantessRigProportions.STANDARD.headHalfD();
        float headCenterOffsetY = headHalfH;
        float headCenterOffsetZ = 0.0F;
        if (headDirectBox.hasData) {
            float rawMinY = headDirectBox.minY * visualScale + totalYOffsetPx;
            float rawMaxY = headDirectBox.maxY * visualScale + totalYOffsetPx;
            float measuredHeadH = Math.max(3.6F, rawMaxY - rawMinY);
            headHalfW = Math.max(1.8F, headDirectBox.halfW() * visualScale);
            headHalfH = measuredHeadH * 0.5F;
            headHalfD = Math.max(1.8F, headDirectBox.halfD() * visualScale);
            headCenterOffsetY = ((rawMinY + rawMaxY) * 0.5F) - neckY;
            headCenterOffsetZ = (headDirectBox.centerZ() * visualScale * zSign) - neckZ;
        }

        // 2c. 躯干与腰部枢轴
        float torsoPivotY;
        if (pTorso != null) {
            torsoPivotY = pTorso.y * visualScale + totalYOffsetPx;
        } else if (pPelvis != null) {
            torsoPivotY = pPelvis.y * visualScale + totalYOffsetPx;
        } else {
            torsoPivotY = hipY;
        }

        float torsoBottomY = Math.min(torsoPivotY, hipY);
        float torsoTopY = neckY;
        float torsoCenterY = (torsoBottomY + torsoTopY) * 0.5F;
        float torsoCenterZ = 0.0F;
        float torsoHalfW = GiantessRigProportions.STANDARD.torsoHalfW();
        float torsoHalfH = Math.max(2.5F, (torsoTopY - torsoBottomY) * 0.5F);
        float torsoHalfD = GiantessRigProportions.STANDARD.torsoHalfD();
        if (torsoBox.hasData) {
            float tMinY = torsoBox.minY * visualScale + totalYOffsetPx;
            float tMaxY = Math.min(neckY + 0.35F, torsoBox.maxY * visualScale + totalYOffsetPx);
            if (tMaxY - tMinY >= 4.0F) {
                torsoCenterY = (tMinY + tMaxY) * 0.5F;
                torsoHalfH = (tMaxY - tMinY) * 0.5F;
            }
            torsoHalfW = torsoBox.halfW() * visualScale;
            torsoHalfD = torsoBox.halfD() * visualScale;
            torsoCenterZ = torsoBox.centerZ() * visualScale * zSign;
        }

        // 2d. 双臂（归正零旋转状态下的真实细臂柱体与外偏！）
        float shoulderX = averageAbsX(pLArmUp, pRArmUp, visualScale, GiantessRigProportions.STANDARD.shoulderX());
        float shoulderY = averageY(pLArmUp, pRArmUp, visualScale, totalYOffsetPx,
                Math.max(torsoPivotY + 4.0F, neckY - 1.5F));
        float shoulderZ = averageZ(pLArmUp, pRArmUp, visualScale, zSign, torsoCenterZ);

        if (torsoHalfW > shoulderX + 0.25F) {
            torsoHalfW = Math.max(1.6F, shoulderX);
        }

        float armUpperLen;
        float armLowerLen;
        if (pLArmLow != null || pRArmLow != null) {
            float elbowY = averageY(pLArmLow, pRArmLow, visualScale, totalYOffsetPx, shoulderY - 5.0F);
            armUpperLen = Math.max(2.0F, shoulderY - elbowY);

            float handMinY = Float.POSITIVE_INFINITY;
            if (lArmLowBox.hasData) {
                handMinY = Math.min(handMinY, lArmLowBox.minY * visualScale + totalYOffsetPx);
            }
            if (rArmLowBox.hasData) {
                handMinY = Math.min(handMinY, rArmLowBox.minY * visualScale + totalYOffsetPx);
            }
            if (Float.isFinite(handMinY) && elbowY - handMinY >= 2.0F) {
                armLowerLen = elbowY - handMinY;
            } else {
                armLowerLen = armUpperLen * 1.08F;
            }
        } else {
            float armBottomY = Float.POSITIVE_INFINITY;
            if (lArmUpBox.hasData) {
                armBottomY = Math.min(armBottomY, lArmUpBox.minY * visualScale + totalYOffsetPx);
            }
            if (rArmUpBox.hasData) {
                armBottomY = Math.min(armBottomY, rArmUpBox.minY * visualScale + totalYOffsetPx);
            }
            float totalArm = (Float.isFinite(armBottomY) && shoulderY - armBottomY >= 4.0F)
                    ? (shoulderY - armBottomY)
                    : 11.0F;
            armUpperLen = totalArm * 0.46F;
            armLowerLen = totalArm * 0.54F;
        }

        float armUpperHalfW = measureSymBoxHalfW(lArmUpBox, rArmUpBox, visualScale,
                GiantessRigProportions.STANDARD.armUpperHalfW());
        float armUpperHalfD = measureSymBoxHalfD(lArmUpBox, rArmUpBox, visualScale, armUpperHalfW);
        float armLowerHalfW = measureSymBoxHalfW(lArmLowBox, rArmLowBox, visualScale, armUpperHalfW * 0.94F);
        float armLowerHalfD = measureSymBoxHalfD(lArmLowBox, rArmLowBox, visualScale, armLowerHalfW);

        // 归正后手臂中心相对肩枢轴的真实横向外偏（例如 default 中枢轴 3.4、臂中心 4.125 -> 外偏 +0.58px）
        float armCenterAbsX = measureSymCenterAbsX(lArmUpBox, rArmUpBox, visualScale, shoulderX);
        float armCenterOutX = armCenterAbsX - shoulderX;

        // 测量下段关节（肘/膝）相对上段关节（肩/髋）的真实 3D 水平偏移（解决屈膝坐姿/曲臂撑地时小腿/鞋掌整体错位 1~2px）
        float xSign = -zSign; // 与 BoneCollisionBaker 严格同构：GeckoLib 加载时 X 取反
        float armElbowOutX = measureSymJointOffsetX(pLArmUp, pLArmLow, pRArmUp, pRArmLow, visualScale, xSign);
        float armElbowOffsetZ = measureSymJointOffsetZ(pLArmUp, pLArmLow, pRArmUp, pRArmLow, visualScale, zSign);
        float legKneeOutX = measureSymJointOffsetX(pLLegUp, pLLegLow, pRLegUp, pRLegLow, visualScale, xSign);
        float legKneeOffsetZ = measureSymJointOffsetZ(pLLegUp, pLLegLow, pRLegUp, pRLegLow, visualScale, zSign);

        // 测量独立踝关节相对膝关节的真实局部偏移（供烘焙脚掌/靴子 OBB 精确跟随踝关节水平贴地补偿）
        float ankleOffsetOutX = (pLFoot != null || pRFoot != null)
                ? measureSymJointOffsetX(pLLegLow, pLFoot, pRLegLow, pRFoot, visualScale, xSign)
                : 0.0F;
        float ankleOffsetZ = (pLFoot != null || pRFoot != null)
                ? measureSymJointOffsetZ(pLLegLow, pLFoot, pRLegLow, pRFoot, visualScale, zSign)
                : 0.0F;
        float ankleOffsetY = -legLowerLen;
        if (pLFoot != null || pRFoot != null) {
            float footPivotY = averageY(pLFoot, pRFoot, visualScale, totalYOffsetPx, kneeY - legLowerLen);
            ankleOffsetY = Mth.clamp(footPivotY - kneeY, -legLowerLen - 1.5F, -0.5F);
        }

        GiantessRigProportions baseProportions = new GiantessRigProportions(
                torsoPivotY, torsoCenterY, torsoCenterZ, torsoHalfW, torsoHalfH, torsoHalfD,
                neckY, neckZ, headCenterOffsetY, headCenterOffsetZ, headHalfW, headHalfH, headHalfD,
                shoulderX, shoulderY, shoulderZ, armUpperLen, armLowerLen,
                armUpperHalfW, armUpperHalfD, armLowerHalfW, armLowerHalfD,
                armCenterOutX, armElbowOutX, armElbowOffsetZ,
                hipX, hipY, hipZ, legUpperLen, legLowerLen,
                legUpperHalfW, legUpperHalfD, legLowerHalfW, legLowerHalfD,
                legCenterOutX, legLowerOffsetZ, legKneeOutX, legKneeOffsetZ,
                hasFootObb, footHalfW, footHalfH, footHalfD, footOffsetZ,
                ankleOffsetOutX, ankleOffsetY, ankleOffsetZ,
                List.of()
        ).clamped();

        ModelAlignmentMetrics alignment = new ModelAlignmentMetrics(
                minYPx,
                measuredHeightPx,
                visualScale,
                yOffsetBlocks,
                override.forwardFlip180(),
                override.autoNormalize(),
                baseProportions.armUpperLen(),
                baseProportions.armLowerLen(),
                baseProportions.legUpperLen(),
                baseProportions.legLowerLen()
        );

        // 仿 UE Physics Asset：从原模型 GeoCube 自动聚类烘焙逐骨简易 OBB（保留裙摆、宽袖、鞋尖、头饰真实轮廓）
        List<BakedBoneObb> bakedObbs = BoneCollisionBaker.bake(model, resolved, alignment, baseProportions);
        GiantessRigProportions proportions = baseProportions.withBakedObbs(bakedObbs);

        return new MeasuredGeometry(alignment, proportions);
    }

    private static float averageAbsX(@Nullable Vector3f a, @Nullable Vector3f b, float visualScale, float fallback) {
        if (a != null && b != null) {
            return (Math.abs(a.x) + Math.abs(b.x)) * 0.5F * visualScale;
        }
        if (a != null) {
            return Math.abs(a.x) * visualScale;
        }
        if (b != null) {
            return Math.abs(b.x) * visualScale;
        }
        return fallback;
    }

    private static float averageY(
            @Nullable Vector3f a,
            @Nullable Vector3f b,
            float visualScale,
            float yOffsetPx,
            float fallback
    ) {
        if (a != null && b != null) {
            return ((a.y + b.y) * 0.5F) * visualScale + yOffsetPx;
        }
        if (a != null) {
            return a.y * visualScale + yOffsetPx;
        }
        if (b != null) {
            return b.y * visualScale + yOffsetPx;
        }
        return fallback;
    }

    private static float averageZ(
            @Nullable Vector3f a,
            @Nullable Vector3f b,
            float visualScale,
            float zSign,
            float fallback
    ) {
        if (a != null && b != null) {
            return ((a.z + b.z) * 0.5F) * visualScale * zSign;
        }
        if (a != null) {
            return a.z * visualScale * zSign;
        }
        if (b != null) {
            return b.z * visualScale * zSign;
        }
        return fallback;
    }

    private static float measureSymBoxHalfW(Box3 left, Box3 right, float visualScale, float fallback) {
        if (left.hasData && right.hasData) {
            return (left.halfW() + right.halfW()) * 0.5F * visualScale;
        }
        if (left.hasData) {
            return left.halfW() * visualScale;
        }
        if (right.hasData) {
            return right.halfW() * visualScale;
        }
        return fallback;
    }

    private static float measureSymBoxHalfD(Box3 left, Box3 right, float visualScale, float fallback) {
        if (left.hasData && right.hasData) {
            return (left.halfD() + right.halfD()) * 0.5F * visualScale;
        }
        if (left.hasData) {
            return left.halfD() * visualScale;
        }
        if (right.hasData) {
            return right.halfD() * visualScale;
        }
        return fallback;
    }

    private static float measureSymCenterAbsX(Box3 left, Box3 right, float visualScale, float fallback) {
        if (left.hasData && right.hasData) {
            return (Math.abs(left.centerX()) + Math.abs(right.centerX())) * 0.5F * visualScale;
        }
        if (left.hasData) {
            return Math.abs(left.centerX()) * visualScale;
        }
        if (right.hasData) {
            return Math.abs(right.centerX()) * visualScale;
        }
        return fallback;
    }

    private static float measureSymCenterZ(Box3 left, Box3 right, float visualScale, float zSign, float fallback) {
        if (left.hasData && right.hasData) {
            return (left.centerZ() + right.centerZ()) * 0.5F * visualScale * zSign;
        }
        if (left.hasData) {
            return left.centerZ() * visualScale * zSign;
        }
        if (right.hasData) {
            return right.centerZ() * visualScale * zSign;
        }
        return fallback;
    }

    /**
     * 测量对称关节链下段枢轴相对上段枢轴的横向偏移（左侧用 +outX，右侧镜像用 -outX）。
     */
    private static float measureSymJointOffsetX(
            @Nullable Vector3f lUp,
            @Nullable Vector3f lLow,
            @Nullable Vector3f rUp,
            @Nullable Vector3f rLow,
            float visualScale,
            float xSign
    ) {
        float sum = 0.0F;
        int count = 0;
        if (lUp != null && lLow != null) {
            sum += (lLow.x - lUp.x) * visualScale * xSign;
            count++;
        }
        if (rUp != null && rLow != null) {
            sum -= (rLow.x - rUp.x) * visualScale * xSign;
            count++;
        }
        return count > 0 ? (sum / count) : 0.0F;
    }

    /**
     * 测量对称关节链下段枢轴相对上段枢轴的前后偏移（32px 模型空间，-Z 为前）。
     */
    private static float measureSymJointOffsetZ(
            @Nullable Vector3f lUp,
            @Nullable Vector3f lLow,
            @Nullable Vector3f rUp,
            @Nullable Vector3f rLow,
            float visualScale,
            float zSign
    ) {
        float sum = 0.0F;
        int count = 0;
        if (lUp != null && lLow != null) {
            sum += (lLow.z - lUp.z) * visualScale * zSign;
            count++;
        }
        if (rUp != null && rLow != null) {
            sum += (rLow.z - rUp.z) * visualScale * zSign;
            count++;
        }
        return count > 0 ? (sum / count) : 0.0F;
    }

    private static boolean isIkControlledLimbSlot(@Nullable GiantessBoneSlot slot) {
        return slot == GiantessBoneSlot.LEFT_ARM_UPPER
                || slot == GiantessBoneSlot.LEFT_ARM_LOWER
                || slot == GiantessBoneSlot.RIGHT_ARM_UPPER
                || slot == GiantessBoneSlot.RIGHT_ARM_LOWER
                || slot == GiantessBoneSlot.LEFT_LEG_UPPER
                || slot == GiantessBoneSlot.LEFT_LEG_LOWER
                || slot == GiantessBoneSlot.RIGHT_LEG_UPPER
                || slot == GiantessBoneSlot.RIGHT_LEG_LOWER;
    }

    private static void measureBoneRecursive(
            GeoBone bone,
            Matrix4f parentMatrix,
            RegionTag inheritedRegion,
            EnumMap<GiantessBoneSlot, GeoBone> resolved,
            Map<GeoBone, GiantessBoneSlot> boneToCoreSlot,
            EnumMap<GiantessBoneSlot, Vector3f> worldPivotsPx,
            Box3 totalBox,
            Box3 headDirectBox,
            Box3 torsoBox,
            Box3 lArmUpBox,
            Box3 lArmLowBox,
            Box3 rArmUpBox,
            Box3 rArmLowBox,
            Box3 lLegUpBox,
            Box3 lLegLowBox,
            Box3 lFootBox,
            Box3 rLegUpBox,
            Box3 rLegLowBox,
            Box3 rFootBox,
            Box3 allLegBox
    ) {
        if (bone.isHidden() || Boolean.TRUE.equals(bone.shouldNeverRender())) {
            return;
        }

        // 记录该核心槽位在父骨变换后的真实模型空间枢轴（像素）
        Vector3f tmp = new Vector3f();
        float px = bone.getPivotX() / 16.0F;
        float py = bone.getPivotY() / 16.0F;
        float pz = bone.getPivotZ() / 16.0F;

        GiantessBoneSlot coreSlot = boneToCoreSlot.get(bone);
        if (coreSlot != null) {
            parentMatrix.transformPosition(px, py, pz, tmp);
            worldPivotsPx.put(coreSlot, new Vector3f(tmp.x * 16.0F, tmp.y * 16.0F, tmp.z * 16.0F));
        }

        // 关键：对于由 2-Bone IK 绝对赋值驱动的四肢核心骨，跳过其 Blockbench 静态 A-Pose 旋转（如 ±18°），
        // 同时保留骨骼位移与非均匀缩放，确保测得的横截面宽度、肘/膝高度与渲染时 100% 同构！
        Matrix4f local = new Matrix4f(parentMatrix);
        if (bone.getPosX() != 0.0F || bone.getPosY() != 0.0F || bone.getPosZ() != 0.0F) {
            local.translate(bone.getPosX() / 16.0F, bone.getPosY() / 16.0F, bone.getPosZ() / 16.0F);
        }
        boolean applyBoneRot = !isIkControlledLimbSlot(coreSlot)
                && (bone.getRotZ() != 0.0F || bone.getRotY() != 0.0F || bone.getRotX() != 0.0F);
        boolean applyBoneScale = bone.getScaleX() != 1.0F || bone.getScaleY() != 1.0F || bone.getScaleZ() != 1.0F;
        if (applyBoneRot || applyBoneScale) {
            local.translate(px, py, pz);
            if (applyBoneRot) {
                if (bone.getRotZ() != 0.0F) {
                    local.rotateZ(bone.getRotZ());
                }
                if (bone.getRotY() != 0.0F) {
                    local.rotateY(bone.getRotY());
                }
                if (bone.getRotX() != 0.0F) {
                    local.rotateX(bone.getRotX());
                }
            }
            if (applyBoneScale) {
                local.scale(bone.getScaleX(), bone.getScaleY(), bone.getScaleZ());
            }
            local.translate(-px, -py, -pz);
        }

        RegionTag currentRegion = determineRegion(bone, inheritedRegion, resolved);
        boolean isHeadDirect = (bone == resolved.get(GiantessBoneSlot.HEAD));
        boolean inLeg = currentRegion == RegionTag.LEFT_LEG_UPPER
                || currentRegion == RegionTag.LEFT_LEG_LOWER
                || currentRegion == RegionTag.LEFT_FOOT
                || currentRegion == RegionTag.RIGHT_LEG_UPPER
                || currentRegion == RegionTag.RIGHT_LEG_LOWER
                || currentRegion == RegionTag.RIGHT_FOOT;

        for (GeoCube cube : bone.getCubes()) {
            Matrix4f cubeMatrix = BoneCollisionBaker.applyCubeRotation(local, cube);
            for (GeoQuad quad : cube.quads()) {
                if (quad == null) {
                    continue;
                }
                for (GeoVertex vertex : quad.vertices()) {
                    Vector3f pos = vertex.position();
                    cubeMatrix.transformPosition(pos.x(), pos.y(), pos.z(), tmp);
                    float xPx = tmp.x() * 16.0F;
                    float yPx = tmp.y() * 16.0F;
                    float zPx = tmp.z() * 16.0F;
                    totalBox.include(xPx, yPx, zPx);
                    if (isHeadDirect) {
                        headDirectBox.include(xPx, yPx, zPx);
                    }
                    if (inLeg) {
                        allLegBox.include(xPx, yPx, zPx);
                    }
                    switch (currentRegion) {
                        case TORSO -> torsoBox.include(xPx, yPx, zPx);
                        case LEFT_ARM_UPPER -> lArmUpBox.include(xPx, yPx, zPx);
                        case LEFT_ARM_LOWER -> lArmLowBox.include(xPx, yPx, zPx);
                        case RIGHT_ARM_UPPER -> rArmUpBox.include(xPx, yPx, zPx);
                        case RIGHT_ARM_LOWER -> rArmLowBox.include(xPx, yPx, zPx);
                        case LEFT_LEG_UPPER -> lLegUpBox.include(xPx, yPx, zPx);
                        case LEFT_LEG_LOWER -> lLegLowBox.include(xPx, yPx, zPx);
                        case LEFT_FOOT -> lFootBox.include(xPx, yPx, zPx);
                        case RIGHT_LEG_UPPER -> rLegUpBox.include(xPx, yPx, zPx);
                        case RIGHT_LEG_LOWER -> rLegLowBox.include(xPx, yPx, zPx);
                        case RIGHT_FOOT -> rFootBox.include(xPx, yPx, zPx);
                        default -> {
                        }
                    }
                }
            }
        }

        for (GeoBone child : bone.getChildBones()) {
            measureBoneRecursive(
                    child, local, currentRegion,
                    resolved, boneToCoreSlot, worldPivotsPx,
                    totalBox, headDirectBox, torsoBox,
                    lArmUpBox, lArmLowBox, rArmUpBox, rArmLowBox,
                    lLegUpBox, lLegLowBox, lFootBox,
                    rLegUpBox, rLegLowBox, rFootBox, allLegBox
            );
        }
    }

    private static RegionTag determineRegion(
            GeoBone bone,
            RegionTag inherited,
            EnumMap<GiantessBoneSlot, GeoBone> resolved
    ) {
        if (bone == resolved.get(GiantessBoneSlot.HEAD)) {
            return RegionTag.HEAD;
        }
        if (bone == resolved.get(GiantessBoneSlot.LEFT_ARM_LOWER)) {
            return RegionTag.LEFT_ARM_LOWER;
        }
        if (bone == resolved.get(GiantessBoneSlot.LEFT_ARM_UPPER)) {
            return RegionTag.LEFT_ARM_UPPER;
        }
        if (bone == resolved.get(GiantessBoneSlot.RIGHT_ARM_LOWER)) {
            return RegionTag.RIGHT_ARM_LOWER;
        }
        if (bone == resolved.get(GiantessBoneSlot.RIGHT_ARM_UPPER)) {
            return RegionTag.RIGHT_ARM_UPPER;
        }
        if (bone == resolved.get(GiantessBoneSlot.LEFT_LEG_LOWER)) {
            return RegionTag.LEFT_LEG_LOWER;
        }
        if (bone == resolved.get(GiantessBoneSlot.LEFT_LEG_UPPER)) {
            return RegionTag.LEFT_LEG_UPPER;
        }
        if (bone == resolved.get(GiantessBoneSlot.RIGHT_LEG_LOWER)) {
            return RegionTag.RIGHT_LEG_LOWER;
        }
        if (bone == resolved.get(GiantessBoneSlot.RIGHT_LEG_UPPER)) {
            return RegionTag.RIGHT_LEG_UPPER;
        }
        if (bone == resolved.get(GiantessBoneSlot.TORSO)) {
            return RegionTag.TORSO;
        }
        // 在小腿子树内或直接命中脚掌槽位时将独立脚掌/鞋子剥离出来，避免前伸鞋尖把整根小腿 OBB 拉胖！
        if (bone == resolved.get(GiantessBoneSlot.LEFT_FOOT)) {
            return RegionTag.LEFT_FOOT;
        }
        if (bone == resolved.get(GiantessBoneSlot.RIGHT_FOOT)) {
            return RegionTag.RIGHT_FOOT;
        }
        if ((inherited == RegionTag.LEFT_LEG_LOWER || inherited == RegionTag.LEFT_LEG_UPPER)
                && isFootSubBone(bone.getName())) {
            return RegionTag.LEFT_FOOT;
        }
        if ((inherited == RegionTag.RIGHT_LEG_LOWER || inherited == RegionTag.RIGHT_LEG_UPPER)
                && isFootSubBone(bone.getName())) {
            return RegionTag.RIGHT_FOOT;
        }
        if (inherited == RegionTag.TORSO && isNonBodyDecorBone(bone.getName())) {
            return RegionTag.IGNORED_DECOR;
        }
        return inherited;
    }

    private static boolean isFootSubBone(String boneName) {
        String c = cleanName(boneName);
        return c.contains("foot") || c.contains("shoe") || c.contains("boot") || c.contains("heel");
    }

    /**
     * 识别挂在躯干上的尾巴、翅膀、大蝴蝶结、长裙等装饰子树，防止它们把躯干 OBB 拉得过于宽大。
     */
    private static boolean isNonBodyDecorBone(String boneName) {
        String c = cleanName(boneName);
        return c.contains("tail")
                || c.contains("wing")
                || c.contains("skirt")
                || c.contains("cape")
                || c.contains("cloak")
                || c.contains("elytra")
                || c.contains("ribbon")
                || c.contains("butterfly")
                || c.contains("sword")
                || c.contains("weapon")
                || c.contains("stick")
                || c.contains("halo")
                || c.contains("effect");
    }

    private static List<String> buildDiagnostics(
            EnumMap<GiantessBoneSlot, String> slotToName,
            int coreCount,
            int secondaryCount,
            int totalBoneCount,
            boolean hasPelvis,
            boolean legsParentedToPelvis,
            boolean hasLeftArmLower,
            boolean hasRightArmLower,
            boolean hasLeftLegLower,
            boolean hasRightLegLower,
            ModelAlignmentMetrics alignment,
            GiantessRigProportions p
    ) {
        List<String> lines = new ArrayList<>();
        lines.add(I18n.get("gtsandbox.diag.bone_counts",
                String.valueOf(totalBoneCount),
                String.valueOf(coreCount),
                String.valueOf(secondaryCount)));
        lines.add(I18n.get("gtsandbox.diag.static_measure",
                String.format(Locale.ROOT, "%.2f", alignment.measuredMinYPx()),
                String.format(Locale.ROOT, "%.2f", alignment.measuredHeightPx()),
                String.format(Locale.ROOT, "%.3f", alignment.visualScale()),
                String.format(Locale.ROOT, "%+.2f", alignment.yOffsetBlocks() * 16.0F)));
        lines.add(I18n.get("gtsandbox.diag.baked_obb",
                String.valueOf(p.bakedObbs().size()),
                String.format(Locale.ROOT, "%.1f", p.hipX()),
                String.format(Locale.ROOT, "%.1f", p.hipY()),
                String.format(Locale.ROOT, "%.1f", p.legUpperLen()),
                String.format(Locale.ROOT, "%.1f", p.legLowerLen()),
                String.format(Locale.ROOT, "%.1f", p.torsoCenterY()),
                String.format(Locale.ROOT, "%.1f", p.torsoHalfW() * 2.0F),
                String.format(Locale.ROOT, "%.1f", p.torsoHalfD() * 2.0F),
                String.format(Locale.ROOT, "%.1f", p.shoulderX()),
                String.format(Locale.ROOT, "%.1f", p.shoulderY()),
                String.format(Locale.ROOT, "%.1f", p.armUpperLen()),
                String.format(Locale.ROOT, "%.1f", p.armLowerLen())));
        String ikTwo = I18n.get("gtsandbox.diag.two_bone_ik");
        String ikOne = I18n.get("gtsandbox.diag.single_ik_equiv");
        String footOn = I18n.get("gtsandbox.diag.foot_enabled");
        String footOff = I18n.get("gtsandbox.diag.foot_missing");
        lines.add(I18n.get("gtsandbox.diag.structure",
                I18n.get(hasPelvis ? "gtsandbox.diag.pelvis_independent" : "gtsandbox.diag.pelvis_missing"),
                I18n.get(legsParentedToPelvis ? "gtsandbox.diag.legs_parented_yes" : "gtsandbox.diag.legs_parented_no"),
                hasLeftArmLower ? ikTwo : ikOne,
                hasRightArmLower ? ikTwo : ikOne,
                hasLeftLegLower ? ikTwo : ikOne,
                hasRightLegLower ? ikTwo : ikOne,
                slotToName.containsKey(GiantessBoneSlot.LEFT_FOOT) ? footOn : footOff,
                slotToName.containsKey(GiantessBoneSlot.RIGHT_FOOT) ? footOn : footOff));

        for (GiantessBoneSlot slot : GiantessBoneSlot.values()) {
            String mapped = slotToName.get(slot);
            if (slot.isCore() || mapped != null) {
                lines.add("  " + slot.canonicalName() + " (" + I18n.get(slot.getTranslationKey()) + ") -> "
                        + (mapped != null ? mapped : I18n.get("gtsandbox.diag.unmatched")));
            }
        }
        return lines;
    }

    private static String cleanName(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static final class Box3 {
        boolean hasData = false;
        float minX = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY;
        float maxZ = Float.NEGATIVE_INFINITY;

        void include(float x, float y, float z) {
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                return;
            }
            this.hasData = true;
            if (x < this.minX) {
                this.minX = x;
            }
            if (x > this.maxX) {
                this.maxX = x;
            }
            if (y < this.minY) {
                this.minY = y;
            }
            if (y > this.maxY) {
                this.maxY = y;
            }
            if (z < this.minZ) {
                this.minZ = z;
            }
            if (z > this.maxZ) {
                this.maxZ = z;
            }
        }

        float halfW() {
            return this.hasData ? Math.max(0.1F, (this.maxX - this.minX) * 0.5F) : 0.0F;
        }

        float halfD() {
            return this.hasData ? Math.max(0.1F, (this.maxZ - this.minZ) * 0.5F) : 0.0F;
        }

        float centerX() {
            return this.hasData ? (this.minX + this.maxX) * 0.5F : 0.0F;
        }

        float centerZ() {
            return this.hasData ? (this.minZ + this.maxZ) * 0.5F : 0.0F;
        }
    }
}
