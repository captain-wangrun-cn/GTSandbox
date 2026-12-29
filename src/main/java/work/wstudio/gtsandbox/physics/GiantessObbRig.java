package work.wstudio.gtsandbox.physics;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessKinematics;
import work.wstudio.gtsandbox.model.BakedBoneObb;
import work.wstudio.gtsandbox.model.GiantessRigProportions;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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

    public static final int BOX_COUNT = BakedBoneObb.MAX_BAKED_OBBS + 2;

    private final List<OrientedBox> currBoxes = new ArrayList<>(BOX_COUNT);
    private final List<OrientedBox> prevBoxes = new ArrayList<>(BOX_COUNT);
    private final List<OrientedBox> rightHandBoxes = new ArrayList<>(8);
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
     * 每 tick 依据实体当前位姿与同步关节角重建全身 12 块精确 3D 旋转 OBB。
     */
    public void rebuild(GiantessDummyEntity entity) {
        if (this.initialized) {
            this.prevBoxes.clear();
            this.prevBoxes.addAll(this.currBoxes);
            this.lastBodyYawDeg = this.currBodyYawDeg;
        }
        this.currBoxes.clear();
        this.rightHandBoxes.clear();

        float scale = entity.getGiantessScale();
        double unit = scale / 16.0D;
        float bodyYaw = entity.yBodyRot;
        this.currBodyYawDeg = bodyYaw;

        GiantessRigProportions p = entity.getRigProportions();
        double pelvisPx = entity.getPelvisOffsetPx();
        double shiftX = entity.getPelvisShiftXPx();
        double pelvisPivotY = p.torsoPivotY() + pelvisPx;
        float torsoPitch = entity.getTorsoPitchDeg();
        float torsoRoll = entity.getTorsoRollDeg();

        // 计算头部真实渲染俯仰与相对偏航（与 GiantessDummyModel 100% 同步！）
        float syncedHeadYaw = entity.getSyncedHeadYawDeg();
        float syncedBodyYaw = entity.getSyncedBodyYawDeg();
        float syncedHeadPitch = entity.getSyncedHeadPitchDeg();
        float baseHeadYaw = Float.isNaN(syncedHeadYaw) || Float.isNaN(syncedBodyYaw)
                ? -Mth.clamp(Mth.wrapDegrees(entity.yHeadRot - bodyYaw), -75.0F, 75.0F)
                : -Mth.clamp(Mth.wrapDegrees(syncedHeadYaw - syncedBodyYaw), -75.0F, 75.0F);
        float baseHeadPitch = -(Float.isNaN(syncedHeadPitch) ? entity.getXRot() : syncedHeadPitch);

        float watchW = entity.getGrabState() == GiantessDummyEntity.GRAB_IDLE ? entity.getHeadWatchWeight() : 0.0F;
        float watchPitch = Mth.clamp(-entity.getHeadWatchPitchDeg() - torsoPitch * 0.45F, -62.0F, 52.0F);
        float watchYaw = entity.getHeadWatchYawDeg();
        float finalHeadPitch = Mth.lerp(watchW, baseHeadPitch, watchPitch);
        float finalHeadYaw = Mth.lerp(watchW, baseHeadYaw, watchYaw);
        float finalHeadRoll = -torsoRoll * 0.45F;

        // ==================== 1. 躯干与头部核心刚体坐标系 ====================
        Vec3 torsoAxisX = dirTorsoToWorld(bodyYaw, new Vec3(1, 0, 0), torsoPitch, torsoRoll);
        Vec3 torsoAxisY = dirTorsoToWorld(bodyYaw, new Vec3(0, 1, 0), torsoPitch, torsoRoll);
        Vec3 torsoAxisZ = dirTorsoToWorld(bodyYaw, new Vec3(0, 0, 1), torsoPitch, torsoRoll);

        Vec3 neckPx = pointFromTorsoPx(0.0D, p.neckY() + pelvisPx, p.neckZ(), shiftX, pelvisPivotY, torsoPitch, torsoRoll);
        Vec3 headAxisX = OrientedBox.modelDirToWorld(bodyYaw, applyHeadRot(new Vec3(1, 0, 0), finalHeadPitch, finalHeadYaw, finalHeadRoll, torsoPitch, torsoRoll));
        Vec3 headAxisY = OrientedBox.modelDirToWorld(bodyYaw, applyHeadRot(new Vec3(0, 1, 0), finalHeadPitch, finalHeadYaw, finalHeadRoll, torsoPitch, torsoRoll));
        Vec3 headAxisZ = OrientedBox.modelDirToWorld(bodyYaw, applyHeadRot(new Vec3(0, 0, 1), finalHeadPitch, finalHeadYaw, finalHeadRoll, torsoPitch, torsoRoll));

        // 左右肩台始终保留（用于稳固站肩携带与放肩互动）
        double shoulderOuterEdge = p.shoulderX() + p.armCenterOutX() + p.armUpperHalfW() * 0.65D;
        double shoulderInnerEdge = Math.max(p.torsoHalfW() * 0.55D, p.torsoHalfW() - 1.2D);
        double shoulderPlatformX = (shoulderInnerEdge + shoulderOuterEdge) * 0.5D;
        double shoulderPlatformHalfW = Math.max(0.85D, Math.min(2.25D, (shoulderOuterEdge - shoulderInnerEdge) * 0.5D));
        double shoulderPlatformHalfH = Math.max(0.55D, Math.min(1.20D, p.armUpperHalfW() * 0.65D));
        double shoulderPlatformY = Math.min(p.neckY() - shoulderPlatformHalfH, p.shoulderY() - 0.15D);
        double shoulderPlatformHalfD = Math.max(0.85D, Math.min(2.15D, Math.min(p.torsoHalfD(), p.armUpperHalfD() * 1.15D)));

        Vec3 leftShoulderPx = pointFromTorsoPx(shoulderPlatformX, shoulderPlatformY + pelvisPx, p.shoulderZ(),
                shiftX, pelvisPivotY, torsoPitch, torsoRoll);
        this.currBoxes.add(new OrientedBox(
                "shoulder_l", OrientedBox.BodyRegion.SHOULDER,
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, leftShoulderPx.x, leftShoulderPx.y, leftShoulderPx.z),
                shoulderPlatformHalfW * unit, shoulderPlatformHalfH * unit, shoulderPlatformHalfD * unit,
                torsoAxisX, torsoAxisY, torsoAxisZ
        ));

        Vec3 rightShoulderPx = pointFromTorsoPx(-shoulderPlatformX, shoulderPlatformY + pelvisPx, p.shoulderZ(),
                shiftX, pelvisPivotY, torsoPitch, torsoRoll);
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
                    pelvisPx, shiftX, pelvisPivotY, torsoPitch, torsoRoll,
                    torsoAxisX, torsoAxisY, torsoAxisZ,
                    neckPx, headAxisX, headAxisY, headAxisZ
            );
        } else {
            // ==================== 内置模型 / 回退路径：12~14 块参数化解剖 OBB ====================
            Vec3 torsoCenterPx = pointFromTorsoPx(0.0D, p.torsoCenterY() + pelvisPx, p.torsoCenterZ(),
                    shiftX, pelvisPivotY, torsoPitch, torsoRoll);
            this.currBoxes.add(new OrientedBox(
                    "torso", OrientedBox.BodyRegion.TORSO,
                    GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, torsoCenterPx.x, torsoCenterPx.y, torsoCenterPx.z),
                    p.torsoHalfW() * unit, p.torsoHalfH() * unit, p.torsoHalfD() * unit,
                    torsoAxisX, torsoAxisY, torsoAxisZ
            ));

            Vec3 headOffsetLocal = applyHeadRot(
                    new Vec3(0.0D, p.headCenterOffsetY(), p.headCenterOffsetZ()),
                    finalHeadPitch, finalHeadYaw, finalHeadRoll, torsoPitch, torsoRoll);
            Vec3 headCenterPx = neckPx.add(headOffsetLocal);
            this.currBoxes.add(new OrientedBox(
                    "head", OrientedBox.BodyRegion.HEAD,
                    GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, headCenterPx.x, headCenterPx.y, headCenterPx.z),
                    p.headHalfW() * unit, p.headHalfH() * unit, p.headHalfD() * unit,
                    headAxisX, headAxisY, headAxisZ
            ));

            addArmObbs(entity, bodyYaw, unit, true,
                    p, p.shoulderX(), pelvisPx, shiftX, pelvisPivotY, torsoPitch, torsoRoll,
                    entity.getLeftArmIkUpperRotX(), entity.getLeftArmIkUpperRotY(),
                    entity.getLeftArmUpperRotZ(), entity.getLeftArmIkLowerRotX());

            addArmObbs(entity, bodyYaw, unit, false,
                    p, -p.shoulderX(), pelvisPx, shiftX, pelvisPivotY, torsoPitch, torsoRoll,
                    entity.getRightArmIkUpperRotX(), entity.getRightArmIkUpperRotY(),
                    entity.getRightArmUpperRotZ(), entity.getRightArmIkLowerRotX());

            addLegObbs(entity, bodyYaw, unit, true,
                    p, p.hipX() + shiftX, pelvisPx,
                    entity.getLeftLegUpperRotX(), entity.getLeftLegUpperRotY(),
                    entity.getLeftLegUpperRotZ(), entity.getLeftLegLowerRotX());

            addLegObbs(entity, bodyYaw, unit, false,
                    p, -p.hipX() + shiftX, pelvisPx,
                    entity.getRightLegUpperRotX(), entity.getRightLegUpperRotY(),
                    entity.getRightLegUpperRotZ(), entity.getRightLegLowerRotX());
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
            double pelvisPx, double shiftX, double pelvisPivotY,
            float torsoPitch, float torsoRoll,
            Vec3 torsoAxisX, Vec3 torsoAxisY, Vec3 torsoAxisZ,
            Vec3 neckPx, Vec3 headAxisX, Vec3 headAxisY, Vec3 headAxisZ
    ) {
        BoneFrame[] frames = new BoneFrame[BakedBoneObb.BONE_COUNT];

        // 0. PELVIS & 1. TORSO
        Vec3 pelvisOriginWorld = GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, shiftX, pelvisPivotY, 0.0D);
        frames[BakedBoneObb.BONE_PELVIS] = new BoneFrame(
                pelvisOriginWorld,
                OrientedBox.modelDirToWorld(bodyYaw, new Vec3(1, 0, 0)),
                OrientedBox.modelDirToWorld(bodyYaw, new Vec3(0, 1, 0)),
                OrientedBox.modelDirToWorld(bodyYaw, new Vec3(0, 0, 1))
        );
        frames[BakedBoneObb.BONE_TORSO] = new BoneFrame(pelvisOriginWorld, torsoAxisX, torsoAxisY, torsoAxisZ);

        // 2. HEAD
        Vec3 neckWorld = GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, neckPx.x, neckPx.y, neckPx.z);
        frames[BakedBoneObb.BONE_HEAD] = new BoneFrame(neckWorld, headAxisX, headAxisY, headAxisZ);

        // 3~6. 左/右臂（上臂 + 前臂）
        fillArmFrames(frames, entity, bodyYaw, true, p, p.shoulderX(), pelvisPx, shiftX, pelvisPivotY, torsoPitch, torsoRoll,
                entity.getLeftArmIkUpperRotX(), entity.getLeftArmIkUpperRotY(),
                entity.getLeftArmUpperRotZ(), entity.getLeftArmIkLowerRotX());
        fillArmFrames(frames, entity, bodyYaw, false, p, -p.shoulderX(), pelvisPx, shiftX, pelvisPivotY, torsoPitch, torsoRoll,
                entity.getRightArmIkUpperRotX(), entity.getRightArmIkUpperRotY(),
                entity.getRightArmUpperRotZ(), entity.getRightArmIkLowerRotX());

        // 7~10. 左/右腿（大腿 + 小腿含脚掌）
        fillLegFrames(frames, entity, bodyYaw, true, p, p.hipX() + shiftX, pelvisPx,
                entity.getLeftLegUpperRotX(), entity.getLeftLegUpperRotY(),
                entity.getLeftLegUpperRotZ(), entity.getLeftLegLowerRotX());
        fillLegFrames(frames, entity, bodyYaw, false, p, -p.hipX() + shiftX, pelvisPx,
                entity.getRightLegUpperRotX(), entity.getRightLegUpperRotY(),
                entity.getRightLegUpperRotZ(), entity.getRightLegLowerRotX());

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
            if (b.boneId() == BakedBoneObb.BONE_RIGHT_ARM_LOWER) {
                this.rightHandBoxes.add(obb);
            }
        }
        // 单段右臂外置模型回退使用右上臂烘焙盒作为托举表面
        if (this.rightHandBoxes.isEmpty()) {
            for (int i = 0; i < baked.size(); i++) {
                if (baked.get(i).boneId() == BakedBoneObb.BONE_RIGHT_ARM_UPPER) {
                    OrientedBox match = this.findCurrBox("baked_" + i);
                    if (match != null) {
                        this.rightHandBoxes.add(match);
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
    public Vec3 computeRightPalmHoldAnchor(GiantessDummyEntity entity, Vec3 fallbackEndWorld) {
        if (!this.initialized || this.rightHandBoxes.isEmpty()) {
            return fallbackEndWorld;
        }

        float scale = entity.getGiantessScale();
        // 1. 计算从实体躯干指向右手的水平外伸单位方向（指向指尖前缘）
        double outX = fallbackEndWorld.x - entity.getX();
        double outZ = fallbackEndWorld.z - entity.getZ();
        double outLen = Math.hypot(outX, outZ);
        if (outLen < 0.25D) {
            float yawRad = entity.yBodyRot * Mth.DEG_TO_RAD;
            outX = -Mth.sin(yawRad);
            outZ = Mth.cos(yawRad);
            outLen = 1.0D;
        } else {
            outX /= outLen;
            outZ /= outLen;
        }

        // 2. 在右手 OBB 集合上求解沿 outDirXZ 的最前指尖边沿与总深度
        double maxFrontProj = Double.NEGATIVE_INFINITY;
        double minBackProj = Double.POSITIVE_INFINITY;
        double minBoxY = Double.POSITIVE_INFINITY;
        double maxBoxY = Double.NEGATIVE_INFINITY;
        OrientedBox frontMostBox = null;

        for (OrientedBox box : this.rightHandBoxes) {
            double ext = Math.abs(box.axisX.x * outX + box.axisX.z * outZ) * box.hx
                    + Math.abs(box.axisY.x * outX + box.axisY.z * outZ) * box.hy
                    + Math.abs(box.axisZ.x * outX + box.axisZ.z * outZ) * box.hz;
            double centerProj = box.center.x * outX + box.center.z * outZ;
            double front = centerProj + ext;
            double back = centerProj - ext;
            if (front > maxFrontProj) {
                maxFrontProj = front;
                frontMostBox = box;
            }
            if (back < minBackProj) {
                minBackProj = back;
            }
            minBoxY = Math.min(minBoxY, box.broadPhase.minY);
            maxBoxY = Math.max(maxBoxY, box.broadPhase.maxY);
        }

        if (frontMostBox == null) {
            return fallbackEndWorld;
        }

        // 3. 大体型时平滑前移至指尖最前缘（仅内收约半格保证双脚稳踩掌沿而不悬空）
        double handSpan = Math.max(0.4D, maxFrontProj - minBackProj);
        double edgeInset = Mth.clamp(Math.min(0.42D, handSpan * 0.16D), 0.14D, 0.42D);
        double frontEdgeProj = maxFrontProj - edgeInset;
        double rawEndProj = fallbackEndWorld.x * outX + fallbackEndWorld.z * outZ;
        double edgeBlend = Mth.clamp((scale - 10.0D) / 18.0D, 0.0D, 1.0D);
        double targetProj = Mth.lerp(edgeBlend, rawEndProj, Math.max(rawEndProj, frontEdgeProj));
        // 横向坐标取最前端指尖 OBB 中心与骨骼终点的平滑融合，防止宽袖/宽手掌偏心
        double sideX = -outZ;
        double sideZ = outX;
        double rawSide = fallbackEndWorld.x * sideX + fallbackEndWorld.z * sideZ;
        double tipSide = frontMostBox.center.x * sideX + frontMostBox.center.z * sideZ;
        double targetSide = Mth.lerp(edgeBlend * 0.65D, rawSide, tipSide);

        double holdX = outX * targetProj + sideX * targetSide;
        double holdZ = outZ * targetProj + sideZ * targetSide;

        // 4. 在 (holdX, holdZ) 处精确垂直向下射线求取右手 OBB 真实最高表面 Y
        double bestTopY = Double.NEGATIVE_INFINITY;
        for (OrientedBox box : this.rightHandBoxes) {
            double hitY = box.queryTopSurfaceY(holdX, holdZ, minBoxY - 2.0D, maxBoxY + 2.0D, 0.45D);
            if (!Double.isNaN(hitY) && hitY > bestTopY) {
                bestTopY = hitY;
            }
        }
        if (bestTopY == Double.NEGATIVE_INFINITY) {
            // 极端斜角回退：取最前端指尖 OBB 在世界 +Y 方向的支撑顶面高度
            double upExt = Math.abs(frontMostBox.axisX.y) * frontMostBox.hx
                    + Math.abs(frontMostBox.axisY.y) * frontMostBox.hy
                    + Math.abs(frontMostBox.axisZ.y) * frontMostBox.hz;
            bestTopY = frontMostBox.center.y + upExt;
        }

        return new Vec3(holdX, bestTopY + 0.04D, holdZ);
    }

    private static void fillArmFrames(
            BoneFrame[] frames, GiantessDummyEntity entity, float bodyYaw, boolean isLeft,
            GiantessRigProportions p, double shoulderPxX, double pelvisPx, double shiftX, double pelvisPivotY,
            float torsoPitch, float torsoRoll, float upX, float upY, float upZ, float lowX
    ) {
        double sideSign = isLeft ? 1.0D : -1.0D;
        Vec3 elbowOffset = new Vec3(sideSign * p.armElbowOutX(), -p.armUpperLen(), p.armElbowOffsetZ());
        GiantessKinematics.LimbChainPx local = GiantessKinematics.solveLimbChain(
                new Vec3(shoulderPxX, p.shoulderY() + pelvisPx, p.shoulderZ()),
                elbowOffset, p.armLowerLen(), upX, upY, upZ, lowX);
        Vec3 p0 = pointFromTorsoPx(local.pivotPx().x, local.pivotPx().y, local.pivotPx().z, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
        Vec3 p1 = pointFromTorsoPx(local.midJointPx().x, local.midJointPx().y, local.midJointPx().z, shiftX, pelvisPivotY, torsoPitch, torsoRoll);

        int upIdx = isLeft ? BakedBoneObb.BONE_LEFT_ARM_UPPER : BakedBoneObb.BONE_RIGHT_ARM_UPPER;
        int lowIdx = isLeft ? BakedBoneObb.BONE_LEFT_ARM_LOWER : BakedBoneObb.BONE_RIGHT_ARM_LOWER;

        frames[upIdx] = new BoneFrame(
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, p0.x, p0.y, p0.z),
                dirLimbFromTorsoToWorld(bodyYaw, new Vec3(1, 0, 0), upX, upY, upZ, torsoPitch, torsoRoll),
                dirLimbFromTorsoToWorld(bodyYaw, new Vec3(0, 1, 0), upX, upY, upZ, torsoPitch, torsoRoll),
                dirLimbFromTorsoToWorld(bodyYaw, new Vec3(0, 0, 1), upX, upY, upZ, torsoPitch, torsoRoll)
        );
        frames[lowIdx] = new BoneFrame(
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, p1.x, p1.y, p1.z),
                dirLimbFromTorsoToWorld(bodyYaw, new Vec3(1, 0, 0), upX + lowX, upY, upZ, torsoPitch, torsoRoll),
                dirLimbFromTorsoToWorld(bodyYaw, new Vec3(0, 1, 0), upX + lowX, upY, upZ, torsoPitch, torsoRoll),
                dirLimbFromTorsoToWorld(bodyYaw, new Vec3(0, 0, 1), upX + lowX, upY, upZ, torsoPitch, torsoRoll)
        );
    }

    private static void fillLegFrames(
            BoneFrame[] frames, GiantessDummyEntity entity, float bodyYaw, boolean isLeft,
            GiantessRigProportions p, double hipPxX, double pelvisPx,
            float upX, float upY, float upZ, float lowX
    ) {
        double sideSign = isLeft ? 1.0D : -1.0D;
        Vec3 kneeOffset = new Vec3(sideSign * p.legKneeOutX(), -p.legUpperLen(), p.legKneeOffsetZ());
        GiantessKinematics.LimbChainPx chain = GiantessKinematics.solveLimbChain(
                new Vec3(hipPxX, p.hipY() + pelvisPx, p.hipZ()),
                kneeOffset, p.legLowerLen(), upX, upY, upZ, lowX);

        int upIdx = isLeft ? BakedBoneObb.BONE_LEFT_LEG_UPPER : BakedBoneObb.BONE_RIGHT_LEG_UPPER;
        int lowIdx = isLeft ? BakedBoneObb.BONE_LEFT_LEG_LOWER : BakedBoneObb.BONE_RIGHT_LEG_LOWER;

        frames[upIdx] = new BoneFrame(
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, chain.pivotPx().x, chain.pivotPx().y, chain.pivotPx().z),
                dirLimbToWorld(bodyYaw, new Vec3(1, 0, 0), upX, upY, upZ),
                dirLimbToWorld(bodyYaw, new Vec3(0, 1, 0), upX, upY, upZ),
                dirLimbToWorld(bodyYaw, new Vec3(0, 0, 1), upX, upY, upZ)
        );
        frames[lowIdx] = new BoneFrame(
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, chain.midJointPx().x, chain.midJointPx().y, chain.midJointPx().z),
                dirLimbToWorld(bodyYaw, new Vec3(1, 0, 0), upX + lowX, upY, upZ),
                dirLimbToWorld(bodyYaw, new Vec3(0, 1, 0), upX + lowX, upY, upZ),
                dirLimbToWorld(bodyYaw, new Vec3(0, 0, 1), upX + lowX, upY, upZ)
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
                            double shoulderPxX, double pelvisPx, double shiftX, double pelvisPivotY,
                            float torsoPitch, float torsoRoll,
                            float upX, float upY, float upZ, float lowX) {
        String prefix = isLeft ? "arm_l" : "arm_r";
        double sideSign = isLeft ? 1.0D : -1.0D;
        Vec3 elbowOffset = new Vec3(sideSign * p.armElbowOutX(), -p.armUpperLen(), p.armElbowOffsetZ());
        GiantessKinematics.LimbChainPx local = GiantessKinematics.solveLimbChain(
                new Vec3(shoulderPxX, p.shoulderY() + pelvisPx, p.shoulderZ()),
                elbowOffset, p.armLowerLen(), upX, upY, upZ, lowX);

        Vec3 p0 = pointFromTorsoPx(local.pivotPx().x, local.pivotPx().y, local.pivotPx().z, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
        Vec3 p1 = pointFromTorsoPx(local.midJointPx().x, local.midJointPx().y, local.midJointPx().z, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
        Vec3 p2 = pointFromTorsoPx(local.endPosPx().x, local.endPosPx().y, local.endPosPx().z, shiftX, pelvisPivotY, torsoPitch, torsoRoll);

        double armOutWorld = sideSign * p.armCenterOutX() * unit;

        Vec3 uMid = p0.lerp(p1, 0.5D);
        Vec3 uAxX = dirLimbFromTorsoToWorld(bodyYaw, new Vec3(1, 0, 0), upX, upY, upZ, torsoPitch, torsoRoll);
        Vec3 uAxY = dirLimbFromTorsoToWorld(bodyYaw, new Vec3(0, 1, 0), upX, upY, upZ, torsoPitch, torsoRoll);
        Vec3 uAxZ = dirLimbFromTorsoToWorld(bodyYaw, new Vec3(0, 0, 1), upX, upY, upZ, torsoPitch, torsoRoll);
        Vec3 uCenter = GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, uMid.x, uMid.y, uMid.z)
                .add(uAxX.scale(armOutWorld));
        this.currBoxes.add(new OrientedBox(
                prefix + "_up", OrientedBox.BodyRegion.ARM,
                uCenter,
                p.armUpperHalfW() * unit, (p.armUpperLen() * 0.51D) * unit, p.armUpperHalfD() * unit,
                uAxX, uAxY, uAxZ
        ));

        Vec3 lMid = p1.lerp(p2, 0.5D);
        Vec3 lAxX = dirLimbFromTorsoToWorld(bodyYaw, new Vec3(1, 0, 0), upX + lowX, upY, upZ, torsoPitch, torsoRoll);
        Vec3 lAxY = dirLimbFromTorsoToWorld(bodyYaw, new Vec3(0, 1, 0), upX + lowX, upY, upZ, torsoPitch, torsoRoll);
        Vec3 lAxZ = dirLimbFromTorsoToWorld(bodyYaw, new Vec3(0, 0, 1), upX + lowX, upY, upZ, torsoPitch, torsoRoll);
        Vec3 lCenter = GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, lMid.x, lMid.y, lMid.z)
                .add(lAxX.scale(armOutWorld));
        OrientedBox lowerArmBox = new OrientedBox(
                prefix + "_low", OrientedBox.BodyRegion.ARM,
                lCenter,
                p.armLowerHalfW() * unit, (p.armLowerLen() * 0.51D) * unit, p.armLowerHalfD() * unit,
                lAxX, lAxY, lAxZ
        );
        this.currBoxes.add(lowerArmBox);
        if (!isLeft) {
            this.rightHandBoxes.add(lowerArmBox);
        }
    }

    private void addLegObbs(GiantessDummyEntity entity, float bodyYaw, double unit, boolean isLeft,
                            GiantessRigProportions p,
                            double hipPxX, double pelvisPx,
                            float upX, float upY, float upZ, float lowX) {
        String prefix = isLeft ? "leg_l" : "leg_r";
        double sideSign = isLeft ? 1.0D : -1.0D;
        Vec3 kneeOffset = new Vec3(sideSign * p.legKneeOutX(), -p.legUpperLen(), p.legKneeOffsetZ());
        GiantessKinematics.LimbChainPx chain = GiantessKinematics.solveLimbChain(
                new Vec3(hipPxX, p.hipY() + pelvisPx, p.hipZ()),
                kneeOffset, p.legLowerLen(), upX, upY, upZ, lowX);

        double legOutWorld = sideSign * p.legCenterOutX() * unit;

        Vec3 uMid = chain.pivotPx().lerp(chain.midJointPx(), 0.5D);
        Vec3 uAxX = dirLimbToWorld(bodyYaw, new Vec3(1, 0, 0), upX, upY, upZ);
        Vec3 uAxY = dirLimbToWorld(bodyYaw, new Vec3(0, 1, 0), upX, upY, upZ);
        Vec3 uAxZ = dirLimbToWorld(bodyYaw, new Vec3(0, 0, 1), upX, upY, upZ);
        Vec3 uCenter = GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, uMid.x, uMid.y, uMid.z)
                .add(uAxX.scale(legOutWorld));
        this.currBoxes.add(new OrientedBox(
                prefix + "_up", OrientedBox.BodyRegion.LEG,
                uCenter,
                p.legUpperHalfW() * unit, (p.legUpperLen() * 0.51D) * unit, p.legUpperHalfD() * unit,
                uAxX, uAxY, uAxZ
        ));

        Vec3 lMid = chain.midJointPx().lerp(chain.endPosPx(), 0.5D);
        Vec3 lAxX = dirLimbToWorld(bodyYaw, new Vec3(1, 0, 0), upX + lowX, upY, upZ);
        Vec3 lAxY = dirLimbToWorld(bodyYaw, new Vec3(0, 1, 0), upX + lowX, upY, upZ);
        Vec3 lAxZ = dirLimbToWorld(bodyYaw, new Vec3(0, 0, 1), upX + lowX, upY, upZ);
        Vec3 lCenter = GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, lMid.x, lMid.y, lMid.z)
                .add(lAxX.scale(legOutWorld))
                .add(lAxZ.scale(p.legLowerOffsetZ() * unit));
        this.currBoxes.add(new OrientedBox(
                prefix + "_low", OrientedBox.BodyRegion.FOOT,
                lCenter,
                p.legLowerHalfW() * unit, (p.legLowerLen() * 0.51D) * unit, p.legLowerHalfD() * unit,
                lAxX, lAxY, lAxZ
        ));

        // 若模型存在独立鞋子/脚掌子骨，在脚底额外构建精准贴地的脚掌 OBB（含鞋尖，不拉胖整条小腿）
        if (p.hasFootObb()) {
            Vec3 footEndWorld = GiantessKinematics.modelPxToWorldAtYaw(
                    entity, bodyYaw, chain.endPosPx().x, chain.endPosPx().y, chain.endPosPx().z);
            Vec3 footCenter = footEndWorld
                    .add(lAxX.scale(legOutWorld))
                    .add(lAxY.scale(p.footHalfH() * unit))
                    .add(lAxZ.scale(p.footOffsetZ() * unit));
            this.currBoxes.add(new OrientedBox(
                    isLeft ? "foot_l" : "foot_r", OrientedBox.BodyRegion.FOOT,
                    footCenter,
                    p.footHalfW() * unit, p.footHalfH() * unit, p.footHalfD() * unit,
                    lAxX, lAxY, lAxZ
            ));
        }
    }

    private static Vec3 pointFromTorsoPx(double px, double py, double pz,
                                         double shiftX, double pelvisPivotY,
                                         float torsoPitch, float torsoRoll) {
        Vec3 r = GiantessKinematics.rotateAroundPelvis(new Vec3(px, py, pz), pelvisPivotY, torsoPitch, torsoRoll);
        return new Vec3(r.x + shiftX, r.y, r.z);
    }

    private static Vec3 dirTorsoToWorld(float bodyYaw, Vec3 localDir, float torsoPitch, float torsoRoll) {
        Vec3 r = GiantessKinematics.rotateZGeo(GiantessKinematics.rotateX(localDir, torsoPitch), torsoRoll);
        return OrientedBox.modelDirToWorld(bodyYaw, r);
    }

    private static Vec3 applyHeadRot(Vec3 localDir, float headPitch, float headYaw, float headRoll,
                                     float torsoPitch, float torsoRoll) {
        // GeckoLib 顺序 R_z(roll) * R_y(-yaw) * R_x(pitch)，再叠加父骨骼躯干 R_z(torsoRoll) * R_x(torsoPitch)
        Vec3 h = GiantessKinematics.rotateZGeo(
                GiantessKinematics.rotateY(
                        GiantessKinematics.rotateX(localDir, headPitch),
                        -headYaw),
                headRoll);
        return GiantessKinematics.rotateZGeo(GiantessKinematics.rotateX(h, torsoPitch), torsoRoll);
    }

    private static Vec3 dirLimbToWorld(float bodyYaw, Vec3 localDir, float rotX, float rotY, float rotZ) {
        Vec3 r = GiantessKinematics.rotateZGeo(
                GiantessKinematics.rotateY(
                        GiantessKinematics.rotateX(localDir, rotX),
                        rotY),
                rotZ);
        return OrientedBox.modelDirToWorld(bodyYaw, r);
    }

    private static Vec3 dirLimbFromTorsoToWorld(float bodyYaw, Vec3 localDir,
                                                float rotX, float rotY, float rotZ,
                                                float torsoPitch, float torsoRoll) {
        Vec3 limb = GiantessKinematics.rotateZGeo(
                GiantessKinematics.rotateY(
                        GiantessKinematics.rotateX(localDir, rotX),
                        rotY),
                rotZ);
        Vec3 torso = GiantessKinematics.rotateZGeo(GiantessKinematics.rotateX(limb, torsoPitch), torsoRoll);
        return OrientedBox.modelDirToWorld(bodyYaw, torso);
    }
}
