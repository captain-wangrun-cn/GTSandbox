package work.wstudio.gtsandbox.physics;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.entity.GiantessDirectedAttackController;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessKinematics;
import work.wstudio.gtsandbox.model.BakedBoneObb;
import work.wstudio.gtsandbox.model.GiantessRigProportions;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 巨大娘全身 12 块真·3D 旋转刚体 OBB 骨架（与 GeckoLib 渲染骨骼及 2-Bone IK 100% 精确同构）：
 * <ul>
 *   <li>{@code head}：严格随躯干俯仰/侧倾 + 头部自身低头/抬头/转头 3D 同步旋转；</li>
 *   <li>{@code torso} + {@code shoulder_l / shoulder_r}：躯干主柱与左右宽阔肩台（让玩家在肩上自由行走不卡缝）；</li>
 *   <li>{@code arm_l/r_upper & lower}：四段随肩肘 IK 自由 3D 倾斜的圆柱级刚体斜面/桥面；</li>
 *   <li>{@code leg_l/r_upper & lower}：四段随髋膝 3D IK（含转髋 rotY / 外展 rotZ）精确旋转的下肢刚体。</li>
 * </ul>
 * 同时保存上一 tick（{@code prevBoxes}）与当前 tick（{@code currBoxes}）的完整旋转刚体，
 * 供 {@link GiantessObbCollisionManager} 执行零抖动局部空间刚体携带。
 */
public final class GiantessObbRig {

    public static final int BOX_COUNT = BakedBoneObb.MAX_BAKED_OBBS + 3;
    public static final String CUPPED_PALM_PLATFORM_ID = "cupped_palm_platform";

    private final List<OrientedBox> currBoxes = new ArrayList<>(BOX_COUNT);
    private final List<OrientedBox> prevBoxes = new ArrayList<>(BOX_COUNT);
    private final List<OrientedBox> leftHandBoxes = new ArrayList<>(8);
    private final List<OrientedBox> rightHandBoxes = new ArrayList<>(8);
    private final Set<String> lowerArmPartIds = new HashSet<>(8);
    @Nullable
    private OrientedBox cuppedPalmPlatform = null;
    private AABB totalBroadPhase = new AABB(0, 0, 0, 0, 0, 0);
    private boolean initialized = false;
    private float lastBodyYawDeg = 0.0F;
    private float currBodyYawDeg = 0.0F;

    public List<OrientedBox> getCurrentBoxes() {
        return Collections.unmodifiableList(this.currBoxes);
    }

    public List<OrientedBox> getPreviousBoxes() {
        return Collections.unmodifiableList(this.prevBoxes);
    }

    public AABB getTotalBroadPhase() {
        return this.totalBroadPhase;
    }

    public boolean isInitialized() {
        return this.initialized;
    }

    public float getBodyYawDeltaDeg() {
        return Mth.wrapDegrees(this.currBodyYawDeg - this.lastBodyYawDeg);
    }

    @Nullable
    public OrientedBox findPrevBox(String partId) {
        for (OrientedBox b : this.prevBoxes) {
            if (b.partId.equals(partId)) {
                return b;
            }
        }
        return null;
    }

    @Nullable
    public OrientedBox findCurrBox(String partId) {
        for (OrientedBox b : this.currBoxes) {
            if (b.partId.equals(partId)) {
                return b;
            }
        }
        return null;
    }

    /**
     * 返回当前 tick 合拢双掌托台 OBB（仅在 {@code GRAB_HOLDING} 期间存在）。
     */
    @Nullable
    public OrientedBox findCuppedPalmPlatform() {
        return this.cuppedPalmPlatform;
    }

    /**
     * 判断指定 OBB 是否属于左右前臂/手掌末端（按 partId 匹配以同时兼容 prevBoxes/currBoxes 及外置烘焙模型）。
     */
    public boolean isLowerArmBox(OrientedBox box) {
        if (box == null || CUPPED_PALM_PLATFORM_ID.equals(box.partId)) {
            return false;
        }
        if ("arm_l_low".equals(box.partId) || "arm_r_low".equals(box.partId)) {
            return true;
        }
        return this.lowerArmPartIds.contains(box.partId);
    }

    /**
     * 每 tick 依据实体当前位姿与同步关节角重建全身 12 块精确 3D 旋转 OBB。
     */
    public void rebuild(GiantessDummyEntity entity) {
        if (this.initialized) {
            this.prevBoxes.clear();
            this.prevBoxes.addAll(this.currBoxes);
            this.lastBodyYawDeg = this.currBodyYawDeg;
        }
        this.currBoxes.clear();
        this.leftHandBoxes.clear();
        this.rightHandBoxes.clear();
        this.lowerArmPartIds.clear();
        this.cuppedPalmPlatform = null;

        float scale = entity.getGiantessScale();
        double unit = scale / 16.0D;
        float bodyYaw = entity.yBodyRot;
        this.currBodyYawDeg = bodyYaw;

        GiantessRigProportions p = entity.getRigProportions();
        double pelvisPx = entity.getPelvisOffsetPx();
        double shiftX = entity.getPelvisShiftXPx();
        double shiftZ = entity.getPelvisShiftZPx();
        double pelvisPivotY = p.torsoPivotY() + pelvisPx;
        float pelvisPitch = entity.getPelvisPitchDeg();
        float pelvisYaw = entity.getPelvisYawDeg();
        float pelvisRoll = entity.getPelvisRollDeg();
        float rawTorsoPitch = entity.getTorsoPitchDeg();
        float rawTorsoYaw = entity.getTorsoYawDeg();
        float rawTorsoRoll = entity.getTorsoRollDeg();

        // 计算头部真实渲染俯仰与相对偏航（与 GiantessDummyModel 100% 同步！）
        float syncedHeadYaw = entity.getSyncedHeadYawDeg();
        float syncedBodyYaw = entity.getSyncedBodyYawDeg();
        float syncedHeadPitch = entity.getSyncedHeadPitchDeg();
        float baseHeadYaw = Float.isNaN(syncedHeadYaw) || Float.isNaN(syncedBodyYaw)
                ? -Mth.clamp(Mth.wrapDegrees(entity.yHeadRot - bodyYaw), -75.0F, 75.0F)
                : -Mth.clamp(Mth.wrapDegrees(syncedHeadYaw - syncedBodyYaw), -75.0F, 75.0F);
        float baseHeadPitch = -(Float.isNaN(syncedHeadPitch) ? entity.getXRot() : syncedHeadPitch);

        float watchW = entity.getGrabState() == GiantessDummyEntity.GRAB_IDLE ? entity.getHeadWatchWeight() : 0.0F;
        float watchPitch = Mth.clamp(-entity.getHeadWatchPitchDeg() - rawTorsoPitch * 0.45F, -62.0F, 52.0F);
        float watchYaw = entity.getHeadWatchYawDeg();
        float finalHeadPitch = Mth.lerp(watchW, baseHeadPitch, watchPitch);
        float finalHeadYaw = Mth.lerp(watchW, baseHeadYaw, watchYaw);
        float finalHeadRoll = -rawTorsoRoll * 0.45F + entity.getHeadRollDeg();

        // ==================== 1. 躯干与头部核心刚体坐标系（严格按 R_pelvis * R_torso 层次矩阵组合） ====================
        Vec3 torsoAxisX = dirPelvisTorsoToWorld(bodyYaw, new Vec3(1, 0, 0),
                pelvisPitch, pelvisYaw, pelvisRoll, rawTorsoPitch, rawTorsoYaw, rawTorsoRoll);
        Vec3 torsoAxisY = dirPelvisTorsoToWorld(bodyYaw, new Vec3(0, 1, 0),
                pelvisPitch, pelvisYaw, pelvisRoll, rawTorsoPitch, rawTorsoYaw, rawTorsoRoll);
        Vec3 torsoAxisZ = dirPelvisTorsoToWorld(bodyYaw, new Vec3(0, 0, 1),
                pelvisPitch, pelvisYaw, pelvisRoll, rawTorsoPitch, rawTorsoYaw, rawTorsoRoll);

        Vec3 neckPx = pointFromPelvisTorsoPx(0.0D, p.neckY() + pelvisPx, p.neckZ(), shiftX, shiftZ, pelvisPivotY,
                pelvisPitch, pelvisYaw, pelvisRoll, rawTorsoPitch, rawTorsoYaw, rawTorsoRoll);
        Vec3 headAxisX = OrientedBox.modelDirToWorld(bodyYaw,
                applyHeadRot(new Vec3(1, 0, 0), finalHeadPitch, finalHeadYaw, finalHeadRoll,
                        pelvisPitch, pelvisYaw, pelvisRoll, rawTorsoPitch, rawTorsoYaw, rawTorsoRoll));
        Vec3 headAxisY = OrientedBox.modelDirToWorld(bodyYaw,
                applyHeadRot(new Vec3(0, 1, 0), finalHeadPitch, finalHeadYaw, finalHeadRoll,
                        pelvisPitch, pelvisYaw, pelvisRoll, rawTorsoPitch, rawTorsoYaw, rawTorsoRoll));
        Vec3 headAxisZ = OrientedBox.modelDirToWorld(bodyYaw,
                applyHeadRot(new Vec3(0, 0, 1), finalHeadPitch, finalHeadYaw, finalHeadRoll,
                        pelvisPitch, pelvisYaw, pelvisRoll, rawTorsoPitch, rawTorsoYaw, rawTorsoRoll));

        // 左右肩台始终保留（用于稳固站肩携带与放肩互动）
        double shoulderOuterEdge = p.shoulderX() + p.armCenterOutX() + p.armUpperHalfW() * 0.65D;
        double shoulderInnerEdge = Math.max(p.torsoHalfW() * 0.55D, p.torsoHalfW() - 1.2D);
        double shoulderPlatformX = (shoulderInnerEdge + shoulderOuterEdge) * 0.5D;
        double shoulderPlatformHalfW = Math.max(0.85D, Math.min(2.25D, (shoulderOuterEdge - shoulderInnerEdge) * 0.5D));
        double shoulderPlatformHalfH = Math.max(0.55D, Math.min(1.20D, p.armUpperHalfW() * 0.65D));
        double shoulderPlatformY = Math.min(p.neckY() - shoulderPlatformHalfH, p.shoulderY() - 0.15D);
        double shoulderPlatformHalfD = Math.max(0.85D, Math.min(2.15D, Math.min(p.torsoHalfD(), p.armUpperHalfD() * 1.15D)));

        Vec3 leftShoulderPx = pointFromPelvisTorsoPx(shoulderPlatformX, shoulderPlatformY + pelvisPx, p.shoulderZ(),
                shiftX, shiftZ, pelvisPivotY,
                pelvisPitch, pelvisYaw, pelvisRoll, rawTorsoPitch, rawTorsoYaw, rawTorsoRoll);
        this.currBoxes.add(new OrientedBox(
                "shoulder_l", OrientedBox.BodyRegion.SHOULDER,
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, leftShoulderPx.x, leftShoulderPx.y, leftShoulderPx.z),
                shoulderPlatformHalfW * unit, shoulderPlatformHalfH * unit, shoulderPlatformHalfD * unit,
                torsoAxisX, torsoAxisY, torsoAxisZ
        ));

        Vec3 rightShoulderPx = pointFromPelvisTorsoPx(-shoulderPlatformX, shoulderPlatformY + pelvisPx, p.shoulderZ(),
                shiftX, shiftZ, pelvisPivotY,
                pelvisPitch, pelvisYaw, pelvisRoll, rawTorsoPitch, rawTorsoYaw, rawTorsoRoll);
        this.currBoxes.add(new OrientedBox(
                "shoulder_r", OrientedBox.BodyRegion.SHOULDER,
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, rightShoulderPx.x, rightShoulderPx.y, rightShoulderPx.z),
                shoulderPlatformHalfW * unit, shoulderPlatformHalfH * unit, shoulderPlatformHalfD * unit,
                torsoAxisX, torsoAxisY, torsoAxisZ
        ));

        if (p.hasBakedObbs()) {
            // ==================== 仿 UE Physics Asset：逐骨原模型烘焙简易 OBB 直驱 ====================
            this.appendBakedBoneObbs(
                    entity, bodyYaw, unit, p,
                    pelvisPx, shiftX, shiftZ, pelvisPivotY,
                    pelvisPitch, pelvisYaw, pelvisRoll,
                    rawTorsoPitch, rawTorsoYaw, rawTorsoRoll,
                    torsoAxisX, torsoAxisY, torsoAxisZ,
                    neckPx, headAxisX, headAxisY, headAxisZ
            );
        } else {
            // ==================== 内置模型 / 回退路径：12~14 块参数化解剖 OBB ====================
            Vec3 torsoCenterPx = pointFromPelvisTorsoPx(0.0D, p.torsoCenterY() + pelvisPx, p.torsoCenterZ(),
                    shiftX, shiftZ, pelvisPivotY,
                    pelvisPitch, pelvisYaw, pelvisRoll, rawTorsoPitch, rawTorsoYaw, rawTorsoRoll);
            this.currBoxes.add(new OrientedBox(
                    "torso", OrientedBox.BodyRegion.TORSO,
                    GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, torsoCenterPx.x, torsoCenterPx.y, torsoCenterPx.z),
                    p.torsoHalfW() * unit, p.torsoHalfH() * unit, p.torsoHalfD() * unit,
                    torsoAxisX, torsoAxisY, torsoAxisZ
            ));

            Vec3 headOffsetLocal = applyHeadRot(
                    new Vec3(0.0D, p.headCenterOffsetY(), p.headCenterOffsetZ()),
                    finalHeadPitch, finalHeadYaw, finalHeadRoll,
                    pelvisPitch, pelvisYaw, pelvisRoll, rawTorsoPitch, rawTorsoYaw, rawTorsoRoll);
            Vec3 headCenterPx = neckPx.add(headOffsetLocal);
            this.currBoxes.add(new OrientedBox(
                    "head", OrientedBox.BodyRegion.HEAD,
                    GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, headCenterPx.x, headCenterPx.y, headCenterPx.z),
                    p.headHalfW() * unit, p.headHalfH() * unit, p.headHalfD() * unit,
                    headAxisX, headAxisY, headAxisZ
            ));

            addArmObbs(entity, bodyYaw, unit, true,
                    p, p.shoulderX(), pelvisPx, shiftX, shiftZ, pelvisPivotY,
                    pelvisPitch, pelvisYaw, pelvisRoll, rawTorsoPitch, rawTorsoYaw, rawTorsoRoll,
                    entity.getLeftArmIkUpperRotX(), entity.getLeftArmIkUpperRotY(),
                    entity.getLeftArmUpperRotZ(), entity.getLeftArmIkLowerRotX());

            addArmObbs(entity, bodyYaw, unit, false,
                    p, -p.shoulderX(), pelvisPx, shiftX, shiftZ, pelvisPivotY,
                    pelvisPitch, pelvisYaw, pelvisRoll, rawTorsoPitch, rawTorsoYaw, rawTorsoRoll,
                    entity.getRightArmIkUpperRotX(), entity.getRightArmIkUpperRotY(),
                    entity.getRightArmUpperRotZ(), entity.getRightArmIkLowerRotX());

            addLegObbs(entity, bodyYaw, unit, true,
                    p, p.hipX(), shiftX, shiftZ, pelvisPx, pelvisPivotY,
                    pelvisPitch, pelvisYaw, pelvisRoll,
                    entity.getLeftLegUpperRotX(), entity.getLeftLegUpperRotY(),
                    entity.getLeftLegUpperRotZ(), entity.getLeftLegLowerRotX(),
                    entity.getLeftFootGroundWeight(), entity.getLeftFootSwingPitchDeg(),
                    entity.getLeftFootYawDeg(), entity.getLeftFootRollDeg());

            addLegObbs(entity, bodyYaw, unit, false,
                    p, -p.hipX(), shiftX, shiftZ, pelvisPx, pelvisPivotY,
                    pelvisPitch, pelvisYaw, pelvisRoll,
                    entity.getRightLegUpperRotX(), entity.getRightLegUpperRotY(),
                    entity.getRightLegUpperRotZ(), entity.getRightLegLowerRotX(),
                    entity.getRightFootGroundWeight(), entity.getRightFootSwingPitchDeg(),
                    entity.getRightFootYawDeg(), entity.getRightFootRollDeg());
        }

        // 双手捧持态（且非单手抓起、非右臂掌拍）：基于真实左右前臂/手掌世界坐标追加无缝闭合的水平「双掌托台 OBB」，彻底消除 100x~500x 手缝掉落与穿模！
        if (entity.getGrabState() == GiantessDummyEntity.GRAB_HOLDING
                && !entity.isGrabSingleHand()
                && entity.getDirectedAttackMode() != GiantessDirectedAttackController.MODE_PALM_SLAM) {
            this.appendCuppedPalmPlatform(entity, bodyYaw, unit, p);
        }

        // 汇总全身外包粗筛盒
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (OrientedBox b : this.currBoxes) {
            minX = Math.min(minX, b.broadPhase.minX);
            minY = Math.min(minY, b.broadPhase.minY);
            minZ = Math.min(minZ, b.broadPhase.minZ);
            maxX = Math.max(maxX, b.broadPhase.maxX);
            maxY = Math.max(maxY, b.broadPhase.maxY);
            maxZ = Math.max(maxZ, b.broadPhase.maxZ);
        }
        this.totalBroadPhase = new AABB(minX, minY, minZ, maxX, maxY, maxZ);

        if (!this.initialized) {
            this.prevBoxes.clear();
            this.prevBoxes.addAll(this.currBoxes);
            this.lastBodyYawDeg = this.currBodyYawDeg;
            this.initialized = true;
        }
    }

    private record BoneFrame(Vec3 originWorld, Vec3 axX, Vec3 axY, Vec3 axZ) {
    }

    /**
     * 依据当前 tick 全部 11 根核心驱动骨骼的精确世界空间刚体基座，将烘焙好的逐骨局部 OBB 集一次性变换至世界空间。
     */
    private void appendBakedBoneObbs(
            GiantessDummyEntity entity, float bodyYaw, double unit,
            GiantessRigProportions p,
            double pelvisPx, double shiftX, double shiftZ, double pelvisPivotY,
            float pelvisPitch, float pelvisYaw, float pelvisRoll,
            float torsoPitch, float torsoYaw, float torsoRoll,
            Vec3 torsoAxisX, Vec3 torsoAxisY, Vec3 torsoAxisZ,
            Vec3 neckPx, Vec3 headAxisX, Vec3 headAxisY, Vec3 headAxisZ
    ) {
        BoneFrame[] frames = new BoneFrame[BakedBoneObb.BONE_COUNT];

        // 0. PELVIS & 1. TORSO
        Vec3 pelvisOriginWorld = GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, shiftX, pelvisPivotY, shiftZ);
        frames[BakedBoneObb.BONE_PELVIS] = new BoneFrame(
                pelvisOriginWorld,
                dirTorsoToWorld(bodyYaw, new Vec3(1, 0, 0), pelvisPitch, pelvisYaw, pelvisRoll),
                dirTorsoToWorld(bodyYaw, new Vec3(0, 1, 0), pelvisPitch, pelvisYaw, pelvisRoll),
                dirTorsoToWorld(bodyYaw, new Vec3(0, 0, 1), pelvisPitch, pelvisYaw, pelvisRoll)
        );
        frames[BakedBoneObb.BONE_TORSO] = new BoneFrame(pelvisOriginWorld, torsoAxisX, torsoAxisY, torsoAxisZ);

        // 2. HEAD
        Vec3 neckWorld = GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, neckPx.x, neckPx.y, neckPx.z);
        frames[BakedBoneObb.BONE_HEAD] = new BoneFrame(neckWorld, headAxisX, headAxisY, headAxisZ);

        // 3~6. 左/右臂（上臂 + 前臂）
        fillArmFrames(frames, entity, bodyYaw, true, p, p.shoulderX(), pelvisPx, shiftX, shiftZ, pelvisPivotY,
                pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll,
                entity.getLeftArmIkUpperRotX(), entity.getLeftArmIkUpperRotY(),
                entity.getLeftArmUpperRotZ(), entity.getLeftArmIkLowerRotX());
        fillArmFrames(frames, entity, bodyYaw, false, p, -p.shoulderX(), pelvisPx, shiftX, shiftZ, pelvisPivotY,
                pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll,
                entity.getRightArmIkUpperRotX(), entity.getRightArmIkUpperRotY(),
                entity.getRightArmUpperRotZ(), entity.getRightArmIkLowerRotX());

        // 7~12. 左/右腿（大腿 + 小腿 + 独立踝关节脚掌/靴子，完整继承父骨骼 pelvis 3D 旋转与枢轴偏移）
        fillLegFrames(frames, entity, bodyYaw, true, p, p.hipX(), shiftX, shiftZ, pelvisPx, pelvisPivotY,
                pelvisPitch, pelvisYaw, pelvisRoll,
                entity.getLeftLegUpperRotX(), entity.getLeftLegUpperRotY(),
                entity.getLeftLegUpperRotZ(), entity.getLeftLegLowerRotX(),
                entity.getLeftFootGroundWeight(), entity.getLeftFootSwingPitchDeg(),
                entity.getLeftFootYawDeg(), entity.getLeftFootRollDeg());
        fillLegFrames(frames, entity, bodyYaw, false, p, -p.hipX(), shiftX, shiftZ, pelvisPx, pelvisPivotY,
                pelvisPitch, pelvisYaw, pelvisRoll,
                entity.getRightLegUpperRotX(), entity.getRightLegUpperRotY(),
                entity.getRightLegUpperRotZ(), entity.getRightLegLowerRotX(),
                entity.getRightFootGroundWeight(), entity.getRightFootSwingPitchDeg(),
                entity.getRightFootYawDeg(), entity.getRightFootRollDeg());

        OrientedBox.BodyRegion[] regions = OrientedBox.BodyRegion.values();
        List<BakedBoneObb> baked = p.bakedObbs();
        for (int i = 0; i < baked.size(); i++) {
            BakedBoneObb b = baked.get(i);
            BoneFrame f = frames[b.boneId()];
            if (f == null) {
                continue;
            }
            Vec3 worldCenter = f.originWorld
                    .add(f.axX.scale(b.cx() * unit))
                    .add(f.axY.scale(b.cy() * unit))
                    .add(f.axZ.scale(b.cz() * unit));

            Vec3 axX;
            Vec3 axY;
            Vec3 axZ;
            if (b.isIdentityRotation()) {
                axX = f.axX;
                axY = f.axY;
                axZ = f.axZ;
            } else {
                Vec3 lX = rotateByQuat(1.0D, 0.0D, 0.0D, b.qx(), b.qy(), b.qz(), b.qw());
                Vec3 lY = rotateByQuat(0.0D, 1.0D, 0.0D, b.qx(), b.qy(), b.qz(), b.qw());
                Vec3 lZ = rotateByQuat(0.0D, 0.0D, 1.0D, b.qx(), b.qy(), b.qz(), b.qw());
                axX = combineBasis(f, lX);
                axY = combineBasis(f, lY);
                axZ = combineBasis(f, lZ);
            }

            OrientedBox.BodyRegion region = regions[Mth.clamp(b.regionId(), 0, regions.length - 1)];
            OrientedBox obb = new OrientedBox(
                    "baked_" + i,
                    region,
                    worldCenter,
                    b.hx() * unit, b.hy() * unit, b.hz() * unit,
                    axX, axY, axZ
            );
            this.currBoxes.add(obb);
            if (b.boneId() == BakedBoneObb.BONE_LEFT_ARM_LOWER) {
                this.leftHandBoxes.add(obb);
                this.lowerArmPartIds.add(obb.partId);
            } else if (b.boneId() == BakedBoneObb.BONE_RIGHT_ARM_LOWER) {
                this.rightHandBoxes.add(obb);
                this.lowerArmPartIds.add(obb.partId);
            }
        }
        // 单段左右臂外置模型回退使用对应上臂烘焙盒作为托举表面
        if (this.leftHandBoxes.isEmpty()) {
            for (int i = 0; i < baked.size(); i++) {
                if (baked.get(i).boneId() == BakedBoneObb.BONE_LEFT_ARM_UPPER) {
                    OrientedBox match = this.findCurrBox("baked_" + i);
                    if (match != null) {
                        this.leftHandBoxes.add(match);
                        this.lowerArmPartIds.add(match.partId);
                    }
                }
            }
        }
        if (this.rightHandBoxes.isEmpty()) {
            for (int i = 0; i < baked.size(); i++) {
                if (baked.get(i).boneId() == BakedBoneObb.BONE_RIGHT_ARM_UPPER) {
                    OrientedBox match = this.findCurrBox("baked_" + i);
                    if (match != null) {
                        this.rightHandBoxes.add(match);
                        this.lowerArmPartIds.add(match.partId);
                    }
                }
            }
        }
    }

    /**
     * 计算玩家被右手捧起时的精确「顶面 + 大体型指尖前缘观景位」世界坐标：
     * <ul>
     *   <li>严格基于当前右手末端 OBB（兼容内置模型与外置烘焙模型）求取真实朝上表面高度，
     *       彻底根治 50x~500x 超巨体型下玩家被埋进手掌实心方块内部的穿模问题；</li>
     *   <li>体型越大（scale >= 14x）越平滑贴近手掌/指尖最前缘（仅内收 ~0.4 格立足边沿），
     *       让第一人称低头即可越过掌缘俯瞰大地，回头可完整仰望巨娘面庞。</li>
     * </ul>
     */
    /**
     * 按当前体型与右手前臂/掌心真实 3D 体积判定目标是否被伸出的右手掌触碰（彻底取消固定 4.2 格上限）：
     * <ul>
     *   <li>仅采样 {@code rightHandBoxes} 沿前臂末段 55% 的掌心区（避免肘部/腋下误判抓人）；</li>
     *   <li>同步结合指尖/掌心中心 {@code rightGrabAnchorWorld} 的按体型等比容差半径，确保 1.5x~500x 全尺度稳定捕获。</li>
     * </ul>
     */
    public boolean isPointTouchedByRightPalm(GiantessDummyEntity entity, Vec3 targetCenter,
                                             AABB targetBox, float scale, GiantessRigProportions rig) {
        Vec3 handAnchor = entity.getRightGrabAnchorWorld();
        double palmRadius = Math.max(1.55D, scale * (rig.armLowerHalfW() * 1.25D + 0.55D) / 16.0D + 0.75D);
        if (handAnchor.lengthSqr() > 0.01D) {
            if (handAnchor.distanceTo(targetCenter) <= palmRadius
                    || targetBox.inflate(palmRadius * 0.60D).contains(handAnchor)) {
                return true;
            }
        }
        if (!this.initialized || this.rightHandBoxes.isEmpty()) {
            return false;
        }
        // 只判定前臂/手掌末端区域（局部 Y <= +hy * 0.15，避免肘关节后缘误抓），按体型给柔和抓握容差
        double touchPad = Math.max(0.85D, scale * 0.035D + 0.55D);
        for (OrientedBox box : this.rightHandBoxes) {
            Vec3 localPt = box.worldToLocal(targetCenter);
            double palmTopLocalY = box.hy * 0.15D;
            double dx = Math.max(0.0D, Math.abs(localPt.x) - box.hx);
            double dy = localPt.y > palmTopLocalY
                    ? (localPt.y - palmTopLocalY)
                    : Math.max(0.0D, -box.hy - localPt.y);
            double dz = Math.max(0.0D, Math.abs(localPt.z) - box.hz);
            if (dx * dx + dy * dy + dz * dz <= touchPad * touchPad) {
                return true;
            }
        }
        return false;
    }

    public Vec3 computeRightPalmHoldAnchor(GiantessDummyEntity entity, Vec3 fallbackEndWorld) {
        return this.computeSingleHandPalmHoldAnchor(false, entity, fallbackEndWorld);
    }

    /**
     * 计算单手（左/右）掌心正上方的精确站立锚点（兼容内置白模、动漫精模与外置 YSM 烘焙多子盒模型）：
     * - 仅筛选靠近真实手腕/掌心锚点末端的掌部子盒，排除宽袖口与肘部；
     * - 水平落点稳稳居中在掌面正上方（不再强行外推到边缘 0.42 格悬空贴侧壁！）；
     * - 垂直高度按真实掌面 OBB 顶面射线对齐，确保不穿模、不悬空、不贴手侧。
     */
    public Vec3 computeSingleHandPalmHoldAnchor(boolean isLeft, GiantessDummyEntity entity, Vec3 fallbackEndWorld) {
        List<OrientedBox> boxes = isLeft ? this.leftHandBoxes : this.rightHandBoxes;
        if (!this.initialized || boxes.isEmpty()) {
            return fallbackEndWorld;
        }

        double unit = entity.getGiantessScale() / 16.0D;
        GiantessRigProportions p = entity.getRigProportions();
        boolean isBaked = p.hasBakedObbs();
        String preset = entity.getModelPreset();
        boolean isAnime = !isBaked && GiantessDummyEntity.MODEL_ANIME.equals(preset);

        // 1. 筛选真正靠近掌心末端的掌部 OBB（过滤袖口/前臂中段）
        OrientedBox bestBox = null;
        double minDist = Double.POSITIVE_INFINITY;
        for (OrientedBox box : boxes) {
            double d = box.center.distanceTo(fallbackEndWorld);
            if (d < minDist) {
                minDist = d;
                bestBox = box;
            }
        }
        if (bestBox == null) {
            return fallbackEndWorld;
        }

        double palmSpanPx = Math.min(1.85D, Math.max(0.90D, p.armLowerLen() * 0.30D));
        double keepDistLimit = minDist + Math.max(0.35D, unit * palmSpanPx);
        List<OrientedBox> palmBoxes = new ArrayList<>(boxes.size());
        double minBoxY = Double.POSITIVE_INFINITY;
        double maxBoxY = Double.NEGATIVE_INFINITY;
        for (OrientedBox box : boxes) {
            if (isBaked && boxes.size() > 1 && box.center.distanceTo(fallbackEndWorld) > keepDistLimit) {
                continue;
            }
            palmBoxes.add(box);
            minBoxY = Math.min(minBoxY, box.broadPhase.minY);
            maxBoxY = Math.max(maxBoxY, box.broadPhase.maxY);
        }
        if (palmBoxes.isEmpty()) {
            palmBoxes.add(bestBox);
            minBoxY = bestBox.broadPhase.minY;
            maxBoxY = bestBox.broadPhase.maxY;
        }

        // 2. 计算掌心中心点（非烘焙模型取 lowerArmBox 末段 48% 中心；烘焙长条子盒沿朝向掌心锚点的主轴取末段中心）
        Vec3 palmCenter = bestBox.center;
        if (!isBaked) {
            palmCenter = bestBox.center.add(bestBox.axisY.scale(-bestBox.hy * 0.52D));
            if (isAnime) {
                double sideSign = isLeft ? 1.0D : -1.0D;
                palmCenter = palmCenter.add(bestBox.axisX.scale(-sideSign * 1.02D * unit));
            }
        } else {
            double minHalf = Math.min(bestBox.hx, Math.min(bestBox.hy, bestBox.hz));
            double maxHalf = Math.max(bestBox.hx, Math.max(bestBox.hy, bestBox.hz));
            if (maxHalf > Math.max(0.1D, minHalf * 1.6D)) {
                Vec3 toAnchor = fallbackEndWorld.subtract(bestBox.center);
                double dx = toAnchor.dot(bestBox.axisX);
                double dy = toAnchor.dot(bestBox.axisY);
                double dz = toAnchor.dot(bestBox.axisZ);
                double px = Math.abs(dx) * (bestBox.hx / maxHalf);
                double py = Math.abs(dy) * (bestBox.hy / maxHalf);
                double pz = Math.abs(dz) * (bestBox.hz / maxHalf);
                if (px >= py && px >= pz) {
                    double sign = dx >= 0.0D ? 1.0D : -1.0D;
                    palmCenter = bestBox.center.add(bestBox.axisX.scale(sign * bestBox.hx * 0.48D));
                } else if (py >= px && py >= pz) {
                    double sign = dy >= 0.0D ? 1.0D : -1.0D;
                    palmCenter = bestBox.center.add(bestBox.axisY.scale(sign * bestBox.hy * 0.48D));
                } else {
                    double sign = dz >= 0.0D ? 1.0D : -1.0D;
                    palmCenter = bestBox.center.add(bestBox.axisZ.scale(sign * bestBox.hz * 0.48D));
                }
            }
        }

        // 3. 在掌部 OBB 自身局部坐标系中沿主前向轴前移至前沿中央（横向归零居中，杜绝斜向投影推到角外！）
        double outX = palmCenter.x - entity.getX();
        double outZ = palmCenter.z - entity.getZ();
        double outLen = Math.hypot(outX, outZ);
        if (outLen < 0.25D) {
            float yawRad = entity.yBodyRot * Mth.DEG_TO_RAD;
            outX = -Mth.sin(yawRad);
            outZ = Mth.cos(yawRad);
        } else {
            outX /= outLen;
            outZ /= outLen;
        }
        Vec3 outDir = new Vec3(outX, 0.0D, outZ);
        double lx = outDir.dot(bestBox.axisX);
        double ly = outDir.dot(bestBox.axisY);
        double lz = outDir.dot(bestBox.axisZ);
        double sx = Math.abs(lx) * bestBox.hx;
        double sy = Math.abs(ly) * bestBox.hy;
        double sz = Math.abs(lz) * bestBox.hz;

        // 判断哪条轴最朝上（厚度轴，保留原局部值不改动），剩余两条中主朝前轴前移、横向轴归零居中
        double upX = Math.abs(bestBox.axisX.y);
        double upY = Math.abs(bestBox.axisY.y);
        double upZ = Math.abs(bestBox.axisZ.y);
        int upAxis = (upX >= upY && upX >= upZ) ? 0 : (upY >= upZ ? 1 : 2);

        Vec3 local = bestBox.worldToLocal(palmCenter);
        double tx = local.x;
        double ty = local.y;
        double tz = local.z;
        if (upAxis == 0) {
            if (sy >= sz) {
                double inset = Mth.clamp(bestBox.hy * 0.28D, 0.36D, 0.90D);
                ty = Math.signum(ly) * Math.max(0.0D, bestBox.hy - inset);
                tz = 0.0D;
            } else {
                double inset = Mth.clamp(bestBox.hz * 0.28D, 0.36D, 0.90D);
                tz = Math.signum(lz) * Math.max(0.0D, bestBox.hz - inset);
                ty = 0.0D;
            }
        } else if (upAxis == 1) {
            if (sx >= sz) {
                double inset = Mth.clamp(bestBox.hx * 0.28D, 0.36D, 0.90D);
                tx = Math.signum(lx) * Math.max(0.0D, bestBox.hx - inset);
                tz = 0.0D;
            } else {
                double inset = Mth.clamp(bestBox.hz * 0.28D, 0.36D, 0.90D);
                tz = Math.signum(lz) * Math.max(0.0D, bestBox.hz - inset);
                tx = 0.0D;
            }
        } else {
            if (sx >= sy) {
                double inset = Mth.clamp(bestBox.hx * 0.28D, 0.36D, 0.90D);
                tx = Math.signum(lx) * Math.max(0.0D, bestBox.hx - inset);
                ty = 0.0D;
            } else {
                double inset = Mth.clamp(bestBox.hy * 0.28D, 0.36D, 0.90D);
                ty = Math.signum(ly) * Math.max(0.0D, bestBox.hy - inset);
                tx = 0.0D;
            }
        }

        Vec3 frontPalm = bestBox.localToWorld(new Vec3(tx, ty, tz));
        double holdX = frontPalm.x;
        double holdZ = frontPalm.z;

        // 4. 在掌面靠前正中位置垂直向下射线求取真实最高支撑顶面 Y
        double bestTopY = Double.NEGATIVE_INFINITY;
        for (OrientedBox box : palmBoxes) {
            double hitY = box.queryTopSurfaceY(holdX, holdZ, minBoxY - 2.0D, maxBoxY + 2.0D, 0.20D);
            if (!Double.isNaN(hitY) && hitY > bestTopY) {
                bestTopY = hitY;
            }
        }
        if (bestTopY == Double.NEGATIVE_INFINITY) {
            double upExt = Math.abs(bestBox.axisX.y) * bestBox.hx
                    + Math.abs(bestBox.axisY.y) * bestBox.hy
                    + Math.abs(bestBox.axisZ.y) * bestBox.hz;
            bestTopY = palmCenter.y + upExt;
        }

        return new Vec3(holdX, bestTopY + 0.04D, holdZ);
    }

    private static void fillArmFrames(
            BoneFrame[] frames, GiantessDummyEntity entity, float bodyYaw, boolean isLeft,
            GiantessRigProportions p, double shoulderPxX, double pelvisPx, double shiftX, double shiftZ,
            double pelvisPivotY,
            float pelvisPitch, float pelvisYaw, float pelvisRoll,
            float torsoPitch, float torsoYaw, float torsoRoll,
            float upX, float upY, float upZ, float lowX
    ) {
        double sideSign = isLeft ? 1.0D : -1.0D;
        Vec3 elbowOffset = new Vec3(sideSign * p.armElbowOutX(), -p.armUpperLen(), p.armElbowOffsetZ());
        GiantessKinematics.LimbChainPx local = GiantessKinematics.solveLimbChain(
                new Vec3(shoulderPxX, p.shoulderY() + pelvisPx, p.shoulderZ()),
                elbowOffset, p.armLowerLen(), upX, upY, upZ, lowX);
        Vec3 p0 = pointFromPelvisTorsoPx(local.pivotPx().x, local.pivotPx().y, local.pivotPx().z,
                shiftX, shiftZ, pelvisPivotY,
                pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll);
        Vec3 p1 = pointFromPelvisTorsoPx(local.midJointPx().x, local.midJointPx().y, local.midJointPx().z,
                shiftX, shiftZ, pelvisPivotY,
                pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll);

        int upIdx = isLeft ? BakedBoneObb.BONE_LEFT_ARM_UPPER : BakedBoneObb.BONE_RIGHT_ARM_UPPER;
        int lowIdx = isLeft ? BakedBoneObb.BONE_LEFT_ARM_LOWER : BakedBoneObb.BONE_RIGHT_ARM_LOWER;

        frames[upIdx] = new BoneFrame(
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, p0.x, p0.y, p0.z),
                dirLimbFromPelvisTorsoToWorld(bodyYaw, new Vec3(1, 0, 0), upX, upY, upZ,
                        pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll),
                dirLimbFromPelvisTorsoToWorld(bodyYaw, new Vec3(0, 1, 0), upX, upY, upZ,
                        pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll),
                dirLimbFromPelvisTorsoToWorld(bodyYaw, new Vec3(0, 0, 1), upX, upY, upZ,
                        pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll)
        );
        frames[lowIdx] = new BoneFrame(
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, p1.x, p1.y, p1.z),
                dirLimbFromPelvisTorsoToWorld(bodyYaw, new Vec3(1, 0, 0), upX + lowX, upY, upZ,
                        pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll),
                dirLimbFromPelvisTorsoToWorld(bodyYaw, new Vec3(0, 1, 0), upX + lowX, upY, upZ,
                        pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll),
                dirLimbFromPelvisTorsoToWorld(bodyYaw, new Vec3(0, 0, 1), upX + lowX, upY, upZ,
                        pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll)
        );
    }

    private static void fillLegFrames(
            BoneFrame[] frames, GiantessDummyEntity entity, float bodyYaw, boolean isLeft,
            GiantessRigProportions p, double localHipX, double shiftX, double shiftZ,
            double pelvisPx, double pelvisPivotY,
            float pelvisPitch, float pelvisYaw, float pelvisRoll,
            float upX, float upY, float upZ, float lowX,
            float footGroundW, float footSwingPitch, float footYaw, float footRoll
    ) {
        double sideSign = isLeft ? 1.0D : -1.0D;
        Vec3 kneeOffset = new Vec3(sideSign * p.legKneeOutX(), -p.legUpperLen(), p.legKneeOffsetZ());
        GiantessKinematics.LimbChainPx localChain = GiantessKinematics.solveLimbChain(
                new Vec3(localHipX, p.hipY() + pelvisPx, p.hipZ()),
                kneeOffset, p.legLowerLen(), upX, upY, upZ, lowX);
        Vec3 hipPx = pointFromPelvisPx(localChain.pivotPx().x, localChain.pivotPx().y, localChain.pivotPx().z,
                shiftX, shiftZ, pelvisPivotY, pelvisPitch, pelvisYaw, pelvisRoll);
        Vec3 kneePx = pointFromPelvisPx(localChain.midJointPx().x, localChain.midJointPx().y, localChain.midJointPx().z,
                shiftX, shiftZ, pelvisPivotY, pelvisPitch, pelvisYaw, pelvisRoll);

        int upIdx = isLeft ? BakedBoneObb.BONE_LEFT_LEG_UPPER : BakedBoneObb.BONE_RIGHT_LEG_UPPER;
        int lowIdx = isLeft ? BakedBoneObb.BONE_LEFT_LEG_LOWER : BakedBoneObb.BONE_RIGHT_LEG_LOWER;
        int footIdx = isLeft ? BakedBoneObb.BONE_LEFT_FOOT : BakedBoneObb.BONE_RIGHT_FOOT;

        frames[upIdx] = new BoneFrame(
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, hipPx.x, hipPx.y, hipPx.z),
                dirLimbFromPelvisToWorld(bodyYaw, new Vec3(1, 0, 0), upX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll),
                dirLimbFromPelvisToWorld(bodyYaw, new Vec3(0, 1, 0), upX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll),
                dirLimbFromPelvisToWorld(bodyYaw, new Vec3(0, 0, 1), upX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll)
        );
        Vec3 shinOriginWorld = GiantessKinematics.modelPxToWorldAtYaw(
                entity, bodyYaw, kneePx.x, kneePx.y, kneePx.z);
        Vec3 shinAxX = dirLimbFromPelvisToWorld(bodyYaw, new Vec3(1, 0, 0), upX + lowX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll);
        Vec3 shinAxY = dirLimbFromPelvisToWorld(bodyYaw, new Vec3(0, 1, 0), upX + lowX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll);
        Vec3 shinAxZ = dirLimbFromPelvisToWorld(bodyYaw, new Vec3(0, 0, 1), upX + lowX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll);
        frames[lowIdx] = new BoneFrame(shinOriginWorld, shinAxX, shinAxY, shinAxZ);

        // 独立脚掌/靴子驱动帧：从真实踝关节枢轴出发，叠加与渲染层 100% 同构的踝关节水平贴地补偿与手动脚踝旋转
        double unit = entity.getGiantessScale() / 16.0D;
        Vec3 ankleOriginWorld = shinOriginWorld
                .add(shinAxX.scale(sideSign * p.ankleOffsetOutX() * unit))
                .add(shinAxY.scale(p.ankleOffsetY() * unit))
                .add(shinAxZ.scale(p.ankleOffsetZ() * unit));
        GiantessKinematics.FootAnkleResult ankle = GiantessKinematics.computeAnkleCompensation(
                upX, upY, upZ, lowX, footGroundW, footSwingPitch);
        frames[footIdx] = new BoneFrame(
                ankleOriginWorld,
                dirFootFromPelvisToWorld(bodyYaw, new Vec3(1, 0, 0), ankle.rotXDeg(), footYaw, ankle.rotZDeg() + footRoll,
                        upX + lowX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll),
                dirFootFromPelvisToWorld(bodyYaw, new Vec3(0, 1, 0), ankle.rotXDeg(), footYaw, ankle.rotZDeg() + footRoll,
                        upX + lowX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll),
                dirFootFromPelvisToWorld(bodyYaw, new Vec3(0, 0, 1), ankle.rotXDeg(), footYaw, ankle.rotZDeg() + footRoll,
                        upX + lowX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll)
        );
    }

    private static Vec3 rotateByQuat(double vx, double vy, double vz, float qx, float qy, float qz, float qw) {
        double tx = 2.0D * (qy * vz - qz * vy);
        double ty = 2.0D * (qz * vx - qx * vz);
        double tz = 2.0D * (qx * vy - qy * vx);
        return new Vec3(
                vx + qw * tx + (qy * tz - qz * ty),
                vy + qw * ty + (qz * tx - qx * tz),
                vz + qw * tz + (qx * ty - qy * tx)
        );
    }

    private static Vec3 combineBasis(BoneFrame f, Vec3 localDir) {
        return new Vec3(
                f.axX.x * localDir.x + f.axY.x * localDir.y + f.axZ.x * localDir.z,
                f.axX.y * localDir.x + f.axY.y * localDir.y + f.axZ.y * localDir.z,
                f.axX.z * localDir.x + f.axY.z * localDir.y + f.axZ.z * localDir.z
        );
    }

    private void addArmObbs(GiantessDummyEntity entity, float bodyYaw, double unit, boolean isLeft,
                            GiantessRigProportions p,
                            double shoulderPxX, double pelvisPx, double shiftX, double shiftZ, double pelvisPivotY,
                            float pelvisPitch, float pelvisYaw, float pelvisRoll,
                            float torsoPitch, float torsoYaw, float torsoRoll,
                            float upX, float upY, float upZ, float lowX) {
        String prefix = isLeft ? "arm_l" : "arm_r";
        double sideSign = isLeft ? 1.0D : -1.0D;
        Vec3 elbowOffset = new Vec3(sideSign * p.armElbowOutX(), -p.armUpperLen(), p.armElbowOffsetZ());
        GiantessKinematics.LimbChainPx local = GiantessKinematics.solveLimbChain(
                new Vec3(shoulderPxX, p.shoulderY() + pelvisPx, p.shoulderZ()),
                elbowOffset, p.armLowerLen(), upX, upY, upZ, lowX);

        Vec3 p0 = pointFromPelvisTorsoPx(local.pivotPx().x, local.pivotPx().y, local.pivotPx().z,
                shiftX, shiftZ, pelvisPivotY,
                pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll);
        Vec3 p1 = pointFromPelvisTorsoPx(local.midJointPx().x, local.midJointPx().y, local.midJointPx().z,
                shiftX, shiftZ, pelvisPivotY,
                pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll);
        Vec3 p2 = pointFromPelvisTorsoPx(local.endPosPx().x, local.endPosPx().y, local.endPosPx().z,
                shiftX, shiftZ, pelvisPivotY,
                pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll);

        double armOutWorld = sideSign * p.armCenterOutX() * unit;

        Vec3 uMid = p0.lerp(p1, 0.5D);
        Vec3 uAxX = dirLimbFromPelvisTorsoToWorld(bodyYaw, new Vec3(1, 0, 0), upX, upY, upZ,
                pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll);
        Vec3 uAxY = dirLimbFromPelvisTorsoToWorld(bodyYaw, new Vec3(0, 1, 0), upX, upY, upZ,
                pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll);
        Vec3 uAxZ = dirLimbFromPelvisTorsoToWorld(bodyYaw, new Vec3(0, 0, 1), upX, upY, upZ,
                pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll);
        Vec3 uCenter = GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, uMid.x, uMid.y, uMid.z)
                .add(uAxX.scale(armOutWorld));
        this.currBoxes.add(new OrientedBox(
                prefix + "_up", OrientedBox.BodyRegion.ARM,
                uCenter,
                p.armUpperHalfW() * unit, (p.armUpperLen() * 0.51D) * unit, p.armUpperHalfD() * unit,
                uAxX, uAxY, uAxZ
        ));

        Vec3 lMid = p1.lerp(p2, 0.5D);
        Vec3 lAxX = dirLimbFromPelvisTorsoToWorld(bodyYaw, new Vec3(1, 0, 0), upX + lowX, upY, upZ,
                pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll);
        Vec3 lAxY = dirLimbFromPelvisTorsoToWorld(bodyYaw, new Vec3(0, 1, 0), upX + lowX, upY, upZ,
                pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll);
        Vec3 lAxZ = dirLimbFromPelvisTorsoToWorld(bodyYaw, new Vec3(0, 0, 1), upX + lowX, upY, upZ,
                pelvisPitch, pelvisYaw, pelvisRoll, torsoPitch, torsoYaw, torsoRoll);
        Vec3 lCenter = GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, lMid.x, lMid.y, lMid.z)
                .add(lAxX.scale(armOutWorld));
        OrientedBox lowerArmBox = new OrientedBox(
                prefix + "_low", OrientedBox.BodyRegion.ARM,
                lCenter,
                p.armLowerHalfW() * unit, (p.armLowerLen() * 0.51D) * unit, p.armLowerHalfD() * unit,
                lAxX, lAxY, lAxZ
        );
        this.currBoxes.add(lowerArmBox);
        this.lowerArmPartIds.add(lowerArmBox.partId);
        if (isLeft) {
            this.leftHandBoxes.add(lowerArmBox);
        } else {
            this.rightHandBoxes.add(lowerArmBox);
        }
    }

    /**
     * 在 {@code GRAB_HOLDING} 状态下，依据真实左右手掌/腕部末端 48%~52% 区域的世界坐标构建一块无缝水平闭合的「双掌托台 OBB」：
     * - 严格截取靠近 {@code leftGrabAnchorWorld / rightGrabAnchorWorld} 的真实手掌末端（排除肘部与胸前 V 字空洞！）；
     * - 顶面高度与当前模型的真实渲染手掌顶面严格对齐（白模 2.00px、动漫精模按手掌立方体对齐并内收 1.02px 偏移）；
     * - 水平完全覆盖并拢双掌并无缝弥合胸前正中接缝，供玩家在 1.5x~500x 全尺度自由走动、跳跃、转身！
     */
    private void appendCuppedPalmPlatform(GiantessDummyEntity entity, float bodyYaw, double unit,
                                          GiantessRigProportions p) {
        int totalHands = this.leftHandBoxes.size() + this.rightHandBoxes.size();
        if (totalHands == 0) {
            return;
        }

        Vec3 platAxisX = OrientedBox.modelDirToWorld(bodyYaw, new Vec3(1.0D, 0.0D, 0.0D));
        Vec3 platAxisY = new Vec3(0.0D, 1.0D, 0.0D);
        Vec3 platAxisZ = OrientedBox.modelDirToWorld(bodyYaw, new Vec3(0.0D, 0.0D, 1.0D));
        Vec3 origin = entity.position();

        // 依据真实模型手掌立方体厚度与偏心对齐顶面，避免 100x 下浮空、埋脚或偏回胸口
        boolean isBaked = p.hasBakedObbs();
        String preset = entity.getModelPreset();
        boolean isAnime = !isBaked && GiantessDummyEntity.MODEL_ANIME.equals(preset);
        boolean isDummy = !isBaked && GiantessDummyEntity.MODEL_DUMMY.equals(preset);

        double visualHalfDepthPx;
        if (isBaked) {
            visualHalfDepthPx = p.armLowerHalfD();
        } else if (isDummy) {
            visualHalfDepthPx = 2.00D;
        } else if (isAnime) {
            // 动漫精模手部立方体 halfD = 0.96px、袖口 halfD = 1.42px，取贴合手掌略含袖沿的 1.05px
            visualHalfDepthPx = 1.05D;
        } else {
            visualHalfDepthPx = p.armLowerHalfD();
        }
        double effHalfDWorld = visualHalfDepthPx * unit;

        double minU = Double.POSITIVE_INFINITY;
        double maxU = Double.NEGATIVE_INFINITY;
        double minV = Double.POSITIVE_INFINITY;
        double maxV = Double.NEGATIVE_INFINITY;
        double sumTopY = 0.0D;
        double maxTopY = Double.NEGATIVE_INFINITY;
        double sumThick = 0.0D;
        int validCount = 0;

        for (int listIdx = 0; listIdx < 2; listIdx++) {
            boolean isLeft = (listIdx == 0);
            List<OrientedBox> boxes = isLeft ? this.leftHandBoxes : this.rightHandBoxes;
            if (boxes.isEmpty()) {
                continue;
            }
            Vec3 anchor = isLeft ? entity.getLeftGrabAnchorWorld() : entity.getRightGrabAnchorWorld();
            boolean hasAnchor = anchor.lengthSqr() > 0.01D;

            // 外置烘焙模型可能包含袖口/前臂/手表/手掌多块子盒，仅保留靠近手掌末端的真实掌部子盒，防止站位退回手腕或袖口
            double minAnchorDist = Double.POSITIVE_INFINITY;
            if (isBaked && hasAnchor && boxes.size() > 1) {
                for (OrientedBox b : boxes) {
                    minAnchorDist = Math.min(minAnchorDist, b.center.distanceTo(anchor));
                }
            }
            double palmSpanPx = Math.min(1.85D, Math.max(0.90D, p.armLowerLen() * 0.30D));
            double keepDistLimit = minAnchorDist + Math.max(0.35D, unit * palmSpanPx);

            for (OrientedBox box : boxes) {
                if (isBaked && hasAnchor && boxes.size() > 1 && box.center.distanceTo(anchor) > keepDistLimit) {
                    continue;
                }

                Vec3 palmCenter = box.center;
                double segHx = box.hx;
                double segHy = box.hy;
                double segHz = box.hz;

                if (!isBaked) {
                    // 标准模型 lowerArmBox 局部 +Y 指向手肘，-Y 指向手腕/手掌末端：严格只取末段 48%（[-hy, -0.04*hy]）
                    double distalShift = -box.hy * 0.52D;
                    palmCenter = box.center.add(box.axisY.scale(distalShift));
                    segHy = box.hy * 0.48D;
                    segHz = effHalfDWorld;
                    if (isAnime) {
                        // 动漫精模手部立方体相对肩/肘枢轴内收 1.02px（pivot ±5.50 vs 手掌中心 ±4.48）
                        double sideSign = isLeft ? 1.0D : -1.0D;
                        palmCenter = palmCenter.add(box.axisX.scale(-sideSign * 1.02D * unit));
                        segHx = 1.15D * unit;
                    } else if (isDummy) {
                        segHx = 1.50D * unit;
                    }
                } else if (hasAnchor) {
                    // 烘焙长条前臂子盒：沿最指向 handAnchor 的主轴只取末段 52% 手掌区域
                    double minHalf = Math.min(box.hx, Math.min(box.hy, box.hz));
                    double maxHalf = Math.max(box.hx, Math.max(box.hy, box.hz));
                    if (maxHalf > Math.max(0.1D, minHalf * 1.6D)) {
                        Vec3 toAnchor = anchor.subtract(box.center);
                        double dx = toAnchor.dot(box.axisX);
                        double dy = toAnchor.dot(box.axisY);
                        double dz = toAnchor.dot(box.axisZ);
                        double px = Math.abs(dx) * (box.hx / maxHalf);
                        double py = Math.abs(dy) * (box.hy / maxHalf);
                        double pz = Math.abs(dz) * (box.hz / maxHalf);
                        if (px >= py && px >= pz) {
                            double sign = dx >= 0.0D ? 1.0D : -1.0D;
                            palmCenter = box.center.add(box.axisX.scale(sign * box.hx * 0.48D));
                            segHx = box.hx * 0.52D;
                        } else if (py >= px && py >= pz) {
                            double sign = dy >= 0.0D ? 1.0D : -1.0D;
                            palmCenter = box.center.add(box.axisY.scale(sign * box.hy * 0.48D));
                            segHy = box.hy * 0.52D;
                        } else {
                            double sign = dz >= 0.0D ? 1.0D : -1.0D;
                            palmCenter = box.center.add(box.axisZ.scale(sign * box.hz * 0.48D));
                            segHz = box.hz * 0.52D;
                        }
                    }
                }

                Vec3 rel = palmCenter.subtract(origin);
                double cu = rel.dot(platAxisX);
                double cv = rel.dot(platAxisZ);
                double extU = Math.abs(box.axisX.dot(platAxisX)) * segHx
                        + Math.abs(box.axisY.dot(platAxisX)) * segHy
                        + Math.abs(box.axisZ.dot(platAxisX)) * segHz;
                double extV = Math.abs(box.axisX.dot(platAxisZ)) * segHx
                        + Math.abs(box.axisY.dot(platAxisZ)) * segHy
                        + Math.abs(box.axisZ.dot(platAxisZ)) * segHz;
                minU = Math.min(minU, cu - extU);
                maxU = Math.max(maxU, cu + extU);
                minV = Math.min(minV, cv - extV);
                maxV = Math.max(maxV, cv + extV);

                double boxHalfUp = Math.abs(box.axisX.y) * segHx
                        + Math.abs(box.axisY.y) * segHy
                        + Math.abs(box.axisZ.y) * segHz;
                double boxTopY = palmCenter.y + boxHalfUp;
                sumTopY += boxTopY;
                maxTopY = Math.max(maxTopY, boxTopY);
                sumThick += Math.max(0.35D, boxHalfUp);
                validCount++;
            }
        }

        if (validCount == 0 || minU >= maxU || minV >= maxV) {
            return;
        }

        double halfW = Math.max(0.95D, (maxU - minU) * 0.5D);
        double halfD = Math.max(0.95D, (maxV - minV) * 0.5D);
        double halfH = Math.max(0.35D, isBaked ? (sumThick / validCount) : effHalfDWorld);

        double centerU = (minU + maxU) * 0.5D;
        double centerV = (minV + maxV) * 0.5D;
        double platformTopY = isBaked && Double.isFinite(maxTopY) ? maxTopY : (sumTopY / validCount);

        Vec3 platCenter = origin
                .add(platAxisX.scale(centerU))
                .add(platAxisZ.scale(centerV));
        platCenter = new Vec3(platCenter.x, platformTopY - halfH, platCenter.z);

        OrientedBox platform = new OrientedBox(
                CUPPED_PALM_PLATFORM_ID,
                OrientedBox.BodyRegion.ARM,
                platCenter,
                halfW, halfH, halfD,
                platAxisX, platAxisY, platAxisZ
        );
        this.cuppedPalmPlatform = platform;
        this.currBoxes.add(platform);
    }

    private void addLegObbs(GiantessDummyEntity entity, float bodyYaw, double unit, boolean isLeft,
                            GiantessRigProportions p,
                            double localHipX, double shiftX, double shiftZ, double pelvisPx, double pelvisPivotY,
                            float pelvisPitch, float pelvisYaw, float pelvisRoll,
                            float upX, float upY, float upZ, float lowX,
                            float footGroundW, float footSwingPitch, float footYaw, float footRoll) {
        String prefix = isLeft ? "leg_l" : "leg_r";
        double sideSign = isLeft ? 1.0D : -1.0D;
        Vec3 kneeOffset = new Vec3(sideSign * p.legKneeOutX(), -p.legUpperLen(), p.legKneeOffsetZ());
        GiantessKinematics.LimbChainPx localChain = GiantessKinematics.solveLimbChain(
                new Vec3(localHipX, p.hipY() + pelvisPx, p.hipZ()),
                kneeOffset, p.legLowerLen(), upX, upY, upZ, lowX);
        Vec3 hipPx = pointFromPelvisPx(localChain.pivotPx().x, localChain.pivotPx().y, localChain.pivotPx().z,
                shiftX, shiftZ, pelvisPivotY, pelvisPitch, pelvisYaw, pelvisRoll);
        Vec3 kneePx = pointFromPelvisPx(localChain.midJointPx().x, localChain.midJointPx().y, localChain.midJointPx().z,
                shiftX, shiftZ, pelvisPivotY, pelvisPitch, pelvisYaw, pelvisRoll);
        Vec3 endPx = pointFromPelvisPx(localChain.endPosPx().x, localChain.endPosPx().y, localChain.endPosPx().z,
                shiftX, shiftZ, pelvisPivotY, pelvisPitch, pelvisYaw, pelvisRoll);

        double legOutWorld = sideSign * p.legCenterOutX() * unit;

        Vec3 uMid = hipPx.lerp(kneePx, 0.5D);
        Vec3 uAxX = dirLimbFromPelvisToWorld(bodyYaw, new Vec3(1, 0, 0), upX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll);
        Vec3 uAxY = dirLimbFromPelvisToWorld(bodyYaw, new Vec3(0, 1, 0), upX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll);
        Vec3 uAxZ = dirLimbFromPelvisToWorld(bodyYaw, new Vec3(0, 0, 1), upX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll);
        Vec3 uCenter = GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, uMid.x, uMid.y, uMid.z)
                .add(uAxX.scale(legOutWorld));
        this.currBoxes.add(new OrientedBox(
                prefix + "_up", OrientedBox.BodyRegion.LEG,
                uCenter,
                p.legUpperHalfW() * unit, (p.legUpperLen() * 0.51D) * unit, p.legUpperHalfD() * unit,
                uAxX, uAxY, uAxZ
        ));

        Vec3 lMid = kneePx.lerp(endPx, 0.5D);
        Vec3 lAxX = dirLimbFromPelvisToWorld(bodyYaw, new Vec3(1, 0, 0), upX + lowX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll);
        Vec3 lAxY = dirLimbFromPelvisToWorld(bodyYaw, new Vec3(0, 1, 0), upX + lowX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll);
        Vec3 lAxZ = dirLimbFromPelvisToWorld(bodyYaw, new Vec3(0, 0, 1), upX + lowX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll);
        Vec3 lCenter = GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, lMid.x, lMid.y, lMid.z)
                .add(lAxX.scale(legOutWorld))
                .add(lAxZ.scale(p.legLowerOffsetZ() * unit));
        this.currBoxes.add(new OrientedBox(
                prefix + "_low", OrientedBox.BodyRegion.FOOT,
                lCenter,
                p.legLowerHalfW() * unit, (p.legLowerLen() * 0.51D) * unit, p.legLowerHalfD() * unit,
                lAxX, lAxY, lAxZ
        ));

        // 若模型存在独立鞋子/脚掌子骨，同步施加踝关节水平贴地补偿，使脚掌 OBB 严丝合缝平行贴合地面
        if (p.hasFootObb()) {
            GiantessKinematics.FootAnkleResult ankle = GiantessKinematics.computeAnkleCompensation(
                    upX, upY, upZ, lowX, footGroundW, footSwingPitch);
            Vec3 fAxX = dirFootFromPelvisToWorld(bodyYaw, new Vec3(1, 0, 0), ankle.rotXDeg(), footYaw, ankle.rotZDeg() + footRoll,
                    upX + lowX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll);
            Vec3 fAxY = dirFootFromPelvisToWorld(bodyYaw, new Vec3(0, 1, 0), ankle.rotXDeg(), footYaw, ankle.rotZDeg() + footRoll,
                    upX + lowX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll);
            Vec3 fAxZ = dirFootFromPelvisToWorld(bodyYaw, new Vec3(0, 0, 1), ankle.rotXDeg(), footYaw, ankle.rotZDeg() + footRoll,
                    upX + lowX, upY, upZ, pelvisPitch, pelvisYaw, pelvisRoll);
            Vec3 footEndWorld = GiantessKinematics.modelPxToWorldAtYaw(
                    entity, bodyYaw, endPx.x, endPx.y, endPx.z);
            Vec3 footCenter = footEndWorld
                    .add(fAxX.scale(legOutWorld))
                    .add(fAxY.scale(p.footHalfH() * unit))
                    .add(fAxZ.scale(p.footOffsetZ() * unit));
            this.currBoxes.add(new OrientedBox(
                    isLeft ? "foot_l" : "foot_r", OrientedBox.BodyRegion.FOOT,
                    footCenter,
                    p.footHalfW() * unit, p.footHalfH() * unit, p.footHalfD() * unit,
                    fAxX, fAxY, fAxZ
            ));
        }
    }

    private static Vec3 applyGeoEuler(Vec3 v, float rotX, float rotY, float rotZ) {
        return GiantessKinematics.rotateZGeo(
                GiantessKinematics.rotateY(
                        GiantessKinematics.rotateX(v, rotX),
                        rotY),
                rotZ);
    }

    private static Vec3 dirFootFromPelvisToWorld(float bodyYaw, Vec3 localDir,
                                                 float footRotX, float footRotY, float footRotZ,
                                                 float shinRotX, float shinRotY, float shinRotZ,
                                                 float pelvisPitch, float pelvisYaw, float pelvisRoll) {
        Vec3 inShin = applyGeoEuler(localDir, footRotX, footRotY, footRotZ);
        Vec3 inPelvis = applyGeoEuler(inShin, shinRotX, shinRotY, shinRotZ);
        Vec3 inModel = applyGeoEuler(inPelvis, pelvisPitch, pelvisYaw, pelvisRoll);
        return OrientedBox.modelDirToWorld(bodyYaw, inModel);
    }

    private static Vec3 pointFromPelvisPx(double px, double py, double pz,
                                          double shiftX, double shiftZ, double pelvisPivotY,
                                          float pelvisPitch, float pelvisYaw, float pelvisRoll) {
        Vec3 rel = new Vec3(px, py - pelvisPivotY, pz);
        Vec3 rotated = applyGeoEuler(rel, pelvisPitch, pelvisYaw, pelvisRoll);
        return new Vec3(rotated.x + shiftX, rotated.y + pelvisPivotY, rotated.z + shiftZ);
    }

    private static Vec3 pointFromPelvisTorsoPx(double px, double py, double pz,
                                               double shiftX, double shiftZ, double pelvisPivotY,
                                               float pelvisPitch, float pelvisYaw, float pelvisRoll,
                                               float torsoPitch, float torsoYaw, float torsoRoll) {
        Vec3 rel = new Vec3(px, py - pelvisPivotY, pz);
        Vec3 inPelvis = applyGeoEuler(rel, torsoPitch, torsoYaw, torsoRoll);
        Vec3 inModel = applyGeoEuler(inPelvis, pelvisPitch, pelvisYaw, pelvisRoll);
        return new Vec3(inModel.x + shiftX, inModel.y + pelvisPivotY, inModel.z + shiftZ);
    }

    private static Vec3 dirTorsoToWorld(float bodyYaw, Vec3 localDir,
                                        float torsoPitch, float torsoYaw, float torsoRoll) {
        return OrientedBox.modelDirToWorld(bodyYaw, applyGeoEuler(localDir, torsoPitch, torsoYaw, torsoRoll));
    }

    private static Vec3 dirPelvisTorsoToWorld(float bodyYaw, Vec3 localDir,
                                              float pelvisPitch, float pelvisYaw, float pelvisRoll,
                                              float torsoPitch, float torsoYaw, float torsoRoll) {
        Vec3 inPelvis = applyGeoEuler(localDir, torsoPitch, torsoYaw, torsoRoll);
        Vec3 inModel = applyGeoEuler(inPelvis, pelvisPitch, pelvisYaw, pelvisRoll);
        return OrientedBox.modelDirToWorld(bodyYaw, inModel);
    }

    private static Vec3 applyHeadRot(Vec3 localDir, float headPitch, float headYaw, float headRoll,
                                     float pelvisPitch, float pelvisYaw, float pelvisRoll,
                                     float torsoPitch, float torsoYaw, float torsoRoll) {
        // GeckoLib 层次顺序：R_pelvis * R_torso * R_head
        Vec3 h = applyGeoEuler(localDir, headPitch, -headYaw, headRoll);
        Vec3 inPelvis = applyGeoEuler(h, torsoPitch, torsoYaw, torsoRoll);
        return applyGeoEuler(inPelvis, pelvisPitch, pelvisYaw, pelvisRoll);
    }

    private static Vec3 dirLimbFromPelvisToWorld(float bodyYaw, Vec3 localDir,
                                                 float rotX, float rotY, float rotZ,
                                                 float pelvisPitch, float pelvisYaw, float pelvisRoll) {
        Vec3 inPelvis = applyGeoEuler(localDir, rotX, rotY, rotZ);
        Vec3 inModel = applyGeoEuler(inPelvis, pelvisPitch, pelvisYaw, pelvisRoll);
        return OrientedBox.modelDirToWorld(bodyYaw, inModel);
    }

    private static Vec3 dirLimbFromPelvisTorsoToWorld(float bodyYaw, Vec3 localDir,
                                                      float rotX, float rotY, float rotZ,
                                                      float pelvisPitch, float pelvisYaw, float pelvisRoll,
                                                      float torsoPitch, float torsoYaw, float torsoRoll) {
        Vec3 limb = applyGeoEuler(localDir, rotX, rotY, rotZ);
        Vec3 inPelvis = applyGeoEuler(limb, torsoPitch, torsoYaw, torsoRoll);
        Vec3 inModel = applyGeoEuler(inPelvis, pelvisPitch, pelvisYaw, pelvisRoll);
        return OrientedBox.modelDirToWorld(bodyYaw, inModel);
    }
}
