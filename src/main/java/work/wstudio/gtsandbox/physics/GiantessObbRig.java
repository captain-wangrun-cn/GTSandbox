package work.wstudio.gtsandbox.physics;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessKinematics;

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

    public static final int BOX_COUNT = 12;

    private final List<OrientedBox> currBoxes = new ArrayList<>(BOX_COUNT);
    private final List<OrientedBox> prevBoxes = new ArrayList<>(BOX_COUNT);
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

        float scale = entity.getGiantessScale();
        double unit = scale / 16.0D;
        float bodyYaw = entity.yBodyRot;
        this.currBodyYawDeg = bodyYaw;

        double pelvisPx = entity.getPelvisOffsetPx();
        double shiftX = entity.getPelvisShiftXPx();
        double pelvisPivotY = 12.0D + pelvisPx;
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

        // ==================== 1. 躯干主刚体（8 x 12 x 4.6 px） ====================
        Vec3 torsoAxisX = dirTorsoToWorld(bodyYaw, new Vec3(1, 0, 0), torsoPitch, torsoRoll);
        Vec3 torsoAxisY = dirTorsoToWorld(bodyYaw, new Vec3(0, 1, 0), torsoPitch, torsoRoll);
        Vec3 torsoAxisZ = dirTorsoToWorld(bodyYaw, new Vec3(0, 0, 1), torsoPitch, torsoRoll);

        Vec3 torsoCenterPx = pointFromTorsoPx(0.0D, 18.0D + pelvisPx, 0.0D, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
        this.currBoxes.add(new OrientedBox(
                "torso", OrientedBox.BodyRegion.TORSO,
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, torsoCenterPx.x, torsoCenterPx.y, torsoCenterPx.z),
                4.0D * unit, 6.0D * unit, 2.35D * unit,
                torsoAxisX, torsoAxisY, torsoAxisZ
        ));

        // ==================== 2. 左右宽阔肩台（让玩家在肩膀上自由散步绝不卡缝！） ====================
        Vec3 leftShoulderPx = pointFromTorsoPx(4.4D, 23.1D + pelvisPx, 0.0D, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
        this.currBoxes.add(new OrientedBox(
                "shoulder_l", OrientedBox.BodyRegion.SHOULDER,
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, leftShoulderPx.x, leftShoulderPx.y, leftShoulderPx.z),
                2.25D * unit, 1.35D * unit, 2.15D * unit,
                torsoAxisX, torsoAxisY, torsoAxisZ
        ));

        Vec3 rightShoulderPx = pointFromTorsoPx(-4.4D, 23.1D + pelvisPx, 0.0D, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
        this.currBoxes.add(new OrientedBox(
                "shoulder_r", OrientedBox.BodyRegion.SHOULDER,
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, rightShoulderPx.x, rightShoulderPx.y, rightShoulderPx.z),
                2.25D * unit, 1.35D * unit, 2.15D * unit,
                torsoAxisX, torsoAxisY, torsoAxisZ
        ));

        // ==================== 3. 头部刚体（8 x 8 x 8 px，精确随头俯仰/转头同步 3D 旋转！） ====================
        Vec3 neckPx = pointFromTorsoPx(0.0D, 24.0D + pelvisPx, 0.0D, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
        Vec3 headOffsetLocal = applyHeadRot(new Vec3(0.0D, 4.0D, 0.0D), finalHeadPitch, finalHeadYaw, finalHeadRoll, torsoPitch, torsoRoll);
        Vec3 headCenterPx = neckPx.add(headOffsetLocal);
        Vec3 headAxisX = OrientedBox.modelDirToWorld(bodyYaw, applyHeadRot(new Vec3(1, 0, 0), finalHeadPitch, finalHeadYaw, finalHeadRoll, torsoPitch, torsoRoll));
        Vec3 headAxisY = OrientedBox.modelDirToWorld(bodyYaw, applyHeadRot(new Vec3(0, 1, 0), finalHeadPitch, finalHeadYaw, finalHeadRoll, torsoPitch, torsoRoll));
        Vec3 headAxisZ = OrientedBox.modelDirToWorld(bodyYaw, applyHeadRot(new Vec3(0, 0, 1), finalHeadPitch, finalHeadYaw, finalHeadRoll, torsoPitch, torsoRoll));
        this.currBoxes.add(new OrientedBox(
                "head", OrientedBox.BodyRegion.HEAD,
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, headCenterPx.x, headCenterPx.y, headCenterPx.z),
                4.0D * unit, 4.0D * unit, 4.0D * unit,
                headAxisX, headAxisY, headAxisZ
        ));

        // ==================== 4. 左/右臂（4 块随肩肘 IK 精确 3D 旋转的倾斜刚体） ====================
        addArmObbs(entity, bodyYaw, unit, true,
                5.5D, pelvisPx, shiftX, pelvisPivotY, torsoPitch, torsoRoll,
                entity.getLeftArmIkUpperRotX(), entity.getLeftArmIkUpperRotY(),
                entity.getLeftArmUpperRotZ(), entity.getLeftArmIkLowerRotX());

        addArmObbs(entity, bodyYaw, unit, false,
                -5.5D, pelvisPx, shiftX, pelvisPivotY, torsoPitch, torsoRoll,
                entity.getRightArmIkUpperRotX(), entity.getRightArmIkUpperRotY(),
                entity.getRightArmUpperRotZ(), entity.getRightArmIkLowerRotX());

        // ==================== 5. 左/右腿（4 块随 3D Leg IK 含转髋 rotY / 外展 rotZ 精确旋转刚体） ====================
        addLegObbs(entity, bodyYaw, unit, true,
                2.0D + shiftX, pelvisPx,
                entity.getLeftLegUpperRotX(), entity.getLeftLegUpperRotY(),
                entity.getLeftLegUpperRotZ(), entity.getLeftLegLowerRotX());

        addLegObbs(entity, bodyYaw, unit, false,
                -2.0D + shiftX, pelvisPx,
                entity.getRightLegUpperRotX(), entity.getRightLegUpperRotY(),
                entity.getRightLegUpperRotZ(), entity.getRightLegLowerRotX());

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

    private void addArmObbs(GiantessDummyEntity entity, float bodyYaw, double unit, boolean isLeft,
                            double shoulderPxX, double pelvisPx, double shiftX, double pelvisPivotY,
                            float torsoPitch, float torsoRoll,
                            float upX, float upY, float upZ, float lowX) {
        String prefix = isLeft ? "arm_l" : "arm_r";
        GiantessKinematics.LimbChainPx local = GiantessKinematics.solveLimbChain(
                new Vec3(shoulderPxX, 23.0D + pelvisPx, 0.0D), 5.0D, 6.0D, upX, upY, upZ, lowX);

        Vec3 p0 = pointFromTorsoPx(local.pivotPx().x, local.pivotPx().y, local.pivotPx().z, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
        Vec3 p1 = pointFromTorsoPx(local.midJointPx().x, local.midJointPx().y, local.midJointPx().z, shiftX, pelvisPivotY, torsoPitch, torsoRoll);
        Vec3 p2 = pointFromTorsoPx(local.endPosPx().x, local.endPosPx().y, local.endPosPx().z, shiftX, pelvisPivotY, torsoPitch, torsoRoll);

        Vec3 uMid = p0.lerp(p1, 0.5D);
        Vec3 uAxX = dirLimbFromTorsoToWorld(bodyYaw, new Vec3(1, 0, 0), upX, upY, upZ, torsoPitch, torsoRoll);
        Vec3 uAxY = dirLimbFromTorsoToWorld(bodyYaw, new Vec3(0, 1, 0), upX, upY, upZ, torsoPitch, torsoRoll);
        Vec3 uAxZ = dirLimbFromTorsoToWorld(bodyYaw, new Vec3(0, 0, 1), upX, upY, upZ, torsoPitch, torsoRoll);
        this.currBoxes.add(new OrientedBox(
                prefix + "_up", OrientedBox.BodyRegion.ARM,
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, uMid.x, uMid.y, uMid.z),
                1.75D * unit, 2.60D * unit, 1.75D * unit,
                uAxX, uAxY, uAxZ
        ));

        Vec3 lMid = p1.lerp(p2, 0.5D);
        Vec3 lAxX = dirLimbFromTorsoToWorld(bodyYaw, new Vec3(1, 0, 0), upX + lowX, upY, upZ, torsoPitch, torsoRoll);
        Vec3 lAxY = dirLimbFromTorsoToWorld(bodyYaw, new Vec3(0, 1, 0), upX + lowX, upY, upZ, torsoPitch, torsoRoll);
        Vec3 lAxZ = dirLimbFromTorsoToWorld(bodyYaw, new Vec3(0, 0, 1), upX + lowX, upY, upZ, torsoPitch, torsoRoll);
        this.currBoxes.add(new OrientedBox(
                prefix + "_low", OrientedBox.BodyRegion.ARM,
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, lMid.x, lMid.y, lMid.z),
                1.75D * unit, 3.10D * unit, 1.75D * unit,
                lAxX, lAxY, lAxZ
        ));
    }

    private void addLegObbs(GiantessDummyEntity entity, float bodyYaw, double unit, boolean isLeft,
                            double hipPxX, double pelvisPx,
                            float upX, float upY, float upZ, float lowX) {
        String prefix = isLeft ? "leg_l" : "leg_r";
        GiantessKinematics.LimbChainPx chain = GiantessKinematics.solveLimbChain(
                new Vec3(hipPxX, 12.0D + pelvisPx, 0.0D), 6.0D, 6.0D, upX, upY, upZ, lowX);

        Vec3 uMid = chain.pivotPx().lerp(chain.midJointPx(), 0.5D);
        Vec3 uAxX = dirLimbToWorld(bodyYaw, new Vec3(1, 0, 0), upX, upY, upZ);
        Vec3 uAxY = dirLimbToWorld(bodyYaw, new Vec3(0, 1, 0), upX, upY, upZ);
        Vec3 uAxZ = dirLimbToWorld(bodyYaw, new Vec3(0, 0, 1), upX, upY, upZ);
        this.currBoxes.add(new OrientedBox(
                prefix + "_up", OrientedBox.BodyRegion.LEG,
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, uMid.x, uMid.y, uMid.z),
                2.05D * unit, 3.10D * unit, 2.05D * unit,
                uAxX, uAxY, uAxZ
        ));

        Vec3 lMid = chain.midJointPx().lerp(chain.endPosPx(), 0.5D);
        Vec3 lAxX = dirLimbToWorld(bodyYaw, new Vec3(1, 0, 0), upX + lowX, upY, upZ);
        Vec3 lAxY = dirLimbToWorld(bodyYaw, new Vec3(0, 1, 0), upX + lowX, upY, upZ);
        Vec3 lAxZ = dirLimbToWorld(bodyYaw, new Vec3(0, 0, 1), upX + lowX, upY, upZ);
        this.currBoxes.add(new OrientedBox(
                prefix + "_low", OrientedBox.BodyRegion.FOOT,
                GiantessKinematics.modelPxToWorldAtYaw(entity, bodyYaw, lMid.x, lMid.y, lMid.z),
                2.05D * unit, 3.10D * unit, 2.20D * unit,
                lAxX, lAxY, lAxZ
        ));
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
