package work.wstudio.gtsandbox.client.horizon;

import net.minecraft.util.Mth;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import work.wstudio.gtsandbox.entity.GiantessClientPoseSmoother;
import work.wstudio.gtsandbox.entity.GiantessDummyEntity;
import work.wstudio.gtsandbox.entity.GiantessKinematics;
import work.wstudio.gtsandbox.entity.GiantessPostureController;
import work.wstudio.gtsandbox.model.BakedBoneObb;
import work.wstudio.gtsandbox.model.GiantessRigProportions;
import work.wstudio.gtsandbox.model.ModelAlignmentMetrics;

/**
 * 13 根核心驱动骨骼的轻量 LOD 姿态快照与层级正向运动学求解器。
 * <p>
 * 与 {@code GiantessDummyModel} 共享完全一致的 GeckoLib 局部旋转顺序与角度符号，
 * 使 LOD0（精细 GeckoLib 实体）向 LOD1/LOD2/LOD3 切换时实现零跳变动作衔接，
 * 同时为已卸载区块的超远距地平线巨像还原步态摆臂与坐/跪/趴/蜷睡五种生活姿态。
 */
public record GiantessLodPose(
        float pelvisOffsetPx,
        float pelvisShiftXPx,
        float torsoPitchDeg,
        float torsoRollDeg,
        float headPitchDeg,
        float headYawDeg,
        float headRollDeg,
        float leftArmUpXDeg,
        float leftArmUpYDeg,
        float leftArmUpZDeg,
        float leftArmLowXDeg,
        float rightArmUpXDeg,
        float rightArmUpYDeg,
        float rightArmUpZDeg,
        float rightArmLowXDeg,
        float leftLegUpXDeg,
        float leftLegUpYDeg,
        float leftLegUpZDeg,
        float leftLegLowXDeg,
        float rightLegUpXDeg,
        float rightLegUpYDeg,
        float rightLegUpZDeg,
        float rightLegLowXDeg,
        float leftFootXDeg,
        float leftFootZDeg,
        float rightFootXDeg,
        float rightFootZDeg
) {

    /** 站立自然静息姿态 */
    public static final GiantessLodPose NEUTRAL = new GiantessLodPose(
            0.0F, 0.0F, 0.0F, 0.0F,
            0.0F, 0.0F, 0.0F,
            0.0F, 0.0F, -3.0F, 6.0F,
            0.0F, 0.0F, 3.0F, 6.0F,
            0.0F, 0.0F, 0.0F, 0.0F,
            0.0F, 0.0F, 0.0F, 0.0F,
            0.0F, 0.0F, 0.0F, 0.0F
    );

    /**
     * 直接从已加载实体的满帧客户端平滑器采样当前帧精确 13 骨姿态（与 LOD0 0.00° 误差同步）。
     */
    public static GiantessLodPose fromLiveEntity(GiantessDummyEntity entity, float partialTick) {
        GiantessClientPoseSmoother s = entity.getClientPoseSmoother();
        s.advanceToRenderFrame(entity, partialTick);

        float torsoPitchDeg = s.get(GiantessClientPoseSmoother.CH_TORSO_PITCH);
        float torsoRollDeg = s.get(GiantessClientPoseSmoother.CH_TORSO_ROLL);
        float pelvisShiftX = s.get(GiantessClientPoseSmoother.CH_PELVIS_SHIFT_X);
        float pelvisOffsetY = s.get(GiantessClientPoseSmoother.CH_PELVIS_OFFSET);

        float basePitchDeg = -s.get(GiantessClientPoseSmoother.CH_HEAD_PITCH);
        float baseYawDeg = -s.get(GiantessClientPoseSmoother.CH_HEAD_REL_YAW);
        float watchW = entity.getGrabState() == GiantessDummyEntity.GRAB_IDLE
                ? s.get(GiantessClientPoseSmoother.CH_HEAD_WATCH_WEIGHT)
                : 0.0F;
        float watchPitchDeg = Mth.clamp(
                -s.get(GiantessClientPoseSmoother.CH_HEAD_WATCH_PITCH) - torsoPitchDeg * 0.45F,
                -62.0F, 52.0F
        );
        float watchYawDeg = s.get(GiantessClientPoseSmoother.CH_HEAD_WATCH_YAW);
        float headPitch = Mth.lerp(watchW, basePitchDeg, watchPitchDeg);
        float headYaw = Mth.lerp(watchW, baseYawDeg, watchYawDeg);
        float headRoll = -torsoRollDeg * 0.45F;

        float lLegX = s.get(GiantessClientPoseSmoother.CH_L_LEG_UP_X);
        float lLegY = s.get(GiantessClientPoseSmoother.CH_L_LEG_UP_Y);
        float lLegZ = s.get(GiantessClientPoseSmoother.CH_L_LEG_UP_Z);
        float lLegLowX = s.get(GiantessClientPoseSmoother.CH_L_LEG_LOW_X);

        float rLegX = s.get(GiantessClientPoseSmoother.CH_R_LEG_UP_X);
        float rLegY = s.get(GiantessClientPoseSmoother.CH_R_LEG_UP_Y);
        float rLegZ = s.get(GiantessClientPoseSmoother.CH_R_LEG_UP_Z);
        float rLegLowX = s.get(GiantessClientPoseSmoother.CH_R_LEG_LOW_X);

        GiantessKinematics.FootAnkleResult leftAnkle = GiantessKinematics.computeAnkleCompensation(
                lLegX, lLegY, lLegZ, lLegLowX,
                s.get(GiantessClientPoseSmoother.CH_L_FOOT_GROUND_W),
                s.get(GiantessClientPoseSmoother.CH_L_FOOT_SWING_PITCH)
        );
        GiantessKinematics.FootAnkleResult rightAnkle = GiantessKinematics.computeAnkleCompensation(
                rLegX, rLegY, rLegZ, rLegLowX,
                s.get(GiantessClientPoseSmoother.CH_R_FOOT_GROUND_W),
                s.get(GiantessClientPoseSmoother.CH_R_FOOT_SWING_PITCH)
        );

        return new GiantessLodPose(
                pelvisOffsetY,
                pelvisShiftX,
                torsoPitchDeg,
                torsoRollDeg,
                headPitch,
                headYaw,
                headRoll,
                s.get(GiantessClientPoseSmoother.CH_L_ARM_UP_X),
                s.get(GiantessClientPoseSmoother.CH_L_ARM_UP_Y),
                s.get(GiantessClientPoseSmoother.CH_L_ARM_UP_Z),
                s.get(GiantessClientPoseSmoother.CH_L_ARM_LOW_X),
                s.get(GiantessClientPoseSmoother.CH_R_ARM_UP_X),
                s.get(GiantessClientPoseSmoother.CH_R_ARM_UP_Y),
                s.get(GiantessClientPoseSmoother.CH_R_ARM_UP_Z),
                s.get(GiantessClientPoseSmoother.CH_R_ARM_LOW_X),
                lLegX, lLegY, lLegZ, lLegLowX,
                rLegX, rLegY, rLegZ, rLegLowX,
                leftAnkle.rotXDeg(), leftAnkle.rotZDeg(),
                rightAnkle.rotXDeg(), rightAnkle.rotZDeg()
        );
    }

    /**
     * 由服务端 5Hz 地平线紧凑快照合成自然 13 骨姿态（支持行走屈膝摆臂与全部五种生活姿态）。
     */
    public static GiantessLodPose fromHorizonSnapshot(
            float legSwingRad,
            float armSwingRad,
            float torsoPitchDeg,
            int postureId,
            GiantessRigProportions props
    ) {
        float clampedTorsoPitch = Mth.clamp(torsoPitchDeg, -78.0F, 45.0F);
        return switch (postureId) {
            case GiantessPostureController.POSTURE_SITTING -> {
                float dropPx = Math.max(1.5F, props.legUpperHalfD() * 1.05F) - props.hipY();
                yield new GiantessLodPose(
                        dropPx, 0.0F, 5.0F, -2.0F,
                        -4.0F, 0.0F, 0.0F,
                        18.0F, 0.0F, -8.0F, 24.0F,
                        -18.0F, 0.0F, 12.0F, 14.0F,
                        76.0F, -6.0F, -6.0F, -78.0F,
                        74.0F, 6.0F, 6.0F, -72.0F,
                        0.0F, 0.0F, 0.0F, 0.0F
                );
            }
            case GiantessPostureController.POSTURE_KNEELING -> {
                float dropPx = -(props.legUpperLen() * 0.52F);
                yield new GiantessLodPose(
                        dropPx, 0.0F, -18.0F, 0.0F,
                        12.0F, 0.0F, 0.0F,
                        28.0F, 0.0F, -6.0F, 22.0F,
                        36.0F, 0.0F, 6.0F, 18.0F,
                        72.0F, -4.0F, -4.0F, -86.0F,
                        -12.0F, 4.0F, 4.0F, -98.0F,
                        0.0F, 0.0F, 0.0F, 0.0F
                );
            }
            case GiantessPostureController.POSTURE_LYING -> {
                float dropPx = -(props.hipY() - 2.2F);
                yield new GiantessLodPose(
                        dropPx, 0.0F, -76.0F, 0.0F,
                        52.0F, 0.0F, 0.0F,
                        68.0F, 0.0F, -14.0F, 72.0F,
                        68.0F, 0.0F, 14.0F, 72.0F,
                        -84.0F, 0.0F, -4.0F, -24.0F,
                        -84.0F, 0.0F, 4.0F, -18.0F,
                        0.0F, 0.0F, 0.0F, 0.0F
                );
            }
            case GiantessPostureController.POSTURE_CURL_SLEEP -> {
                float dropPx = -(props.hipY() - 2.4F);
                yield new GiantessLodPose(
                        dropPx, 0.0F, -62.0F, 28.0F,
                        24.0F, -12.0F, -18.0F,
                        48.0F, -16.0F, -12.0F, 68.0F,
                        42.0F, 18.0F, 14.0F, 64.0F,
                        54.0F, -14.0F, -10.0F, -96.0F,
                        46.0F, 10.0F, 8.0F, -90.0F,
                        0.0F, 0.0F, 0.0F, 0.0F
                );
            }
            default -> {
                float legDeg = Mth.clamp(legSwingRad * Mth.RAD_TO_DEG, -68.0F, 68.0F);
                float armDeg = Mth.clamp(armSwingRad * Mth.RAD_TO_DEG, -72.0F, 72.0F);
                float absLeg = Math.abs(legDeg);
                // 迈步时自然屈膝与微屈肘，避免远景行走像僵硬木偶
                float lKnee = -Mth.clamp(Math.max(0.0F, -legDeg) * 0.55F + absLeg * 0.14F, 0.0F, 52.0F);
                float rKnee = -Mth.clamp(Math.max(0.0F, legDeg) * 0.55F + absLeg * 0.14F, 0.0F, 52.0F);
                float lElbow = Mth.clamp(6.0F + Math.max(0.0F, armDeg) * 0.35F, 4.0F, 36.0F);
                float rElbow = Mth.clamp(6.0F + Math.max(0.0F, -armDeg) * 0.35F, 4.0F, 36.0F);
                yield new GiantessLodPose(
                        0.0F, 0.0F, clampedTorsoPitch, 0.0F,
                        0.0F, 0.0F, 0.0F,
                        armDeg, 0.0F, -3.0F, lElbow,
                        -armDeg, 0.0F, 3.0F, rElbow,
                        legDeg, 0.0F, 0.0F, lKnee,
                        -legDeg, 0.0F, 0.0F, rKnee,
                        0.0F, 0.0F, 0.0F, 0.0F
                );
            }
        };
    }

    /**
     * 两个 13 骨姿态之间做线性平滑插值（用于实时实体卸载交接至服务端 5Hz 快照时的无跳变过渡）。
     */
    public static GiantessLodPose lerp(GiantessLodPose a, GiantessLodPose b, float t) {
        float clamped = Mth.clamp(t, 0.0F, 1.0F);
        if (clamped <= 0.0F) {
            return a;
        }
        if (clamped >= 1.0F) {
            return b;
        }
        return new GiantessLodPose(
                Mth.lerp(clamped, a.pelvisOffsetPx, b.pelvisOffsetPx),
                Mth.lerp(clamped, a.pelvisShiftXPx, b.pelvisShiftXPx),
                Mth.lerp(clamped, a.torsoPitchDeg, b.torsoPitchDeg),
                Mth.lerp(clamped, a.torsoRollDeg, b.torsoRollDeg),
                Mth.lerp(clamped, a.headPitchDeg, b.headPitchDeg),
                Mth.lerp(clamped, a.headYawDeg, b.headYawDeg),
                Mth.lerp(clamped, a.headRollDeg, b.headRollDeg),
                Mth.lerp(clamped, a.leftArmUpXDeg, b.leftArmUpXDeg),
                Mth.lerp(clamped, a.leftArmUpYDeg, b.leftArmUpYDeg),
                Mth.lerp(clamped, a.leftArmUpZDeg, b.leftArmUpZDeg),
                Mth.lerp(clamped, a.leftArmLowXDeg, b.leftArmLowXDeg),
                Mth.lerp(clamped, a.rightArmUpXDeg, b.rightArmUpXDeg),
                Mth.lerp(clamped, a.rightArmUpYDeg, b.rightArmUpYDeg),
                Mth.lerp(clamped, a.rightArmUpZDeg, b.rightArmUpZDeg),
                Mth.lerp(clamped, a.rightArmLowXDeg, b.rightArmLowXDeg),
                Mth.lerp(clamped, a.leftLegUpXDeg, b.leftLegUpXDeg),
                Mth.lerp(clamped, a.leftLegUpYDeg, b.leftLegUpYDeg),
                Mth.lerp(clamped, a.leftLegUpZDeg, b.leftLegUpZDeg),
                Mth.lerp(clamped, a.leftLegLowXDeg, b.leftLegLowXDeg),
                Mth.lerp(clamped, a.rightLegUpXDeg, b.rightLegUpXDeg),
                Mth.lerp(clamped, a.rightLegUpYDeg, b.rightLegUpYDeg),
                Mth.lerp(clamped, a.rightLegUpZDeg, b.rightLegUpZDeg),
                Mth.lerp(clamped, a.rightLegLowXDeg, b.rightLegLowXDeg),
                Mth.lerp(clamped, a.leftFootXDeg, b.leftFootXDeg),
                Mth.lerp(clamped, a.leftFootZDeg, b.leftFootZDeg),
                Mth.lerp(clamped, a.rightFootXDeg, b.rightFootXDeg),
                Mth.lerp(clamped, a.rightFootZDeg, b.rightFootZDeg)
        );
    }

    /**
     * 按与 GeckoLib 完全一致的层级父子关系与 R_z * R_y * R_x 顺序，构建 13 根驱动骨骼的局部空间矩阵。
     * 输出矩阵将每根骨骼相对于自身枢轴点的顶点直接变换至归一化模型根空间（1.0 scale = 2.0 格高）。
     */
    public void buildBoneMatrices(Matrix4f[] outMatrices, GiantessModelLodSet lodSet) {
        Vector3f[] pivots = lodSet.bonePivots();
        ModelAlignmentMetrics align = lodSet.alignment();

        // 0. PELVIS（承载整体下蹲/坐姿骨盆起伏与重心侧移；与 GeckoLib RenderUtils.translateMatrixToBone 一致对 posX 取反）
        Vector3f pelvisPivot = pivots[BakedBoneObb.BONE_PELVIS];
        Matrix4f mPelvis = outMatrices[BakedBoneObb.BONE_PELVIS];
        mPelvis.identity();
        mPelvis.translate(
                pelvisPivot.x - this.pelvisShiftXPx / 16.0F,
                pelvisPivot.y + this.pelvisOffsetPx / 16.0F,
                pelvisPivot.z
        );

        // 1. TORSO（挂接于 PELVIS，施加俯仰与侧倾）
        Vector3f torsoPivot = pivots[BakedBoneObb.BONE_TORSO];
        Matrix4f mTorso = outMatrices[BakedBoneObb.BONE_TORSO];
        mTorso.set(mPelvis);
        mTorso.translate(
                torsoPivot.x - pelvisPivot.x,
                torsoPivot.y - pelvisPivot.y,
                torsoPivot.z - pelvisPivot.z
        );
        applyZyxDeg(mTorso, this.torsoPitchDeg, 0.0F, this.torsoRollDeg);

        // 2. HEAD（挂接于 TORSO）
        Vector3f headPivot = pivots[BakedBoneObb.BONE_HEAD];
        Matrix4f mHead = outMatrices[BakedBoneObb.BONE_HEAD];
        mHead.set(mTorso);
        mHead.translate(
                headPivot.x - torsoPivot.x,
                headPivot.y - torsoPivot.y,
                headPivot.z - torsoPivot.z
        );
        applyZyxDeg(mHead, this.headPitchDeg, this.headYawDeg, this.headRollDeg);

        // 3~4. 左臂（上臂 + 前臂；单段外置手臂自动等效弦角折叠）
        float lArmUpX = lodSet.hasLeftArmLower()
                ? this.leftArmUpXDeg
                : computeSingleSegmentPitchDeg(this.leftArmUpXDeg, this.leftArmLowXDeg,
                        align.armUpperLenPx(), align.armLowerLenPx());
        buildLimbChain(
                outMatrices,
                mTorso, torsoPivot,
                pivots,
                BakedBoneObb.BONE_LEFT_ARM_UPPER, BakedBoneObb.BONE_LEFT_ARM_LOWER,
                lArmUpX, -this.leftArmUpYDeg, this.leftArmUpZDeg,
                lodSet.hasLeftArmLower() ? this.leftArmLowXDeg : 0.0F
        );

        // 5~6. 右臂（上臂 + 前臂）
        float rArmUpX = lodSet.hasRightArmLower()
                ? this.rightArmUpXDeg
                : computeSingleSegmentPitchDeg(this.rightArmUpXDeg, this.rightArmLowXDeg,
                        align.armUpperLenPx(), align.armLowerLenPx());
        buildLimbChain(
                outMatrices,
                mTorso, torsoPivot,
                pivots,
                BakedBoneObb.BONE_RIGHT_ARM_UPPER, BakedBoneObb.BONE_RIGHT_ARM_LOWER,
                rArmUpX, -this.rightArmUpYDeg, this.rightArmUpZDeg,
                lodSet.hasRightArmLower() ? this.rightArmLowXDeg : 0.0F
        );

        // 7~8 & 11. 左腿（大腿 + 小腿 + 独立脚踝）
        float lLegUpX = lodSet.hasLeftLegLower()
                ? this.leftLegUpXDeg
                : computeSingleSegmentPitchDeg(this.leftLegUpXDeg, this.leftLegLowXDeg,
                        align.legUpperLenPx(), align.legLowerLenPx());
        buildLimbChain(
                outMatrices,
                mPelvis, pelvisPivot,
                pivots,
                BakedBoneObb.BONE_LEFT_LEG_UPPER, BakedBoneObb.BONE_LEFT_LEG_LOWER,
                lLegUpX, -this.leftLegUpYDeg, this.leftLegUpZDeg,
                lodSet.hasLeftLegLower() ? this.leftLegLowXDeg : 0.0F
        );
        buildFootMatrix(
                outMatrices, pivots,
                BakedBoneObb.BONE_LEFT_LEG_LOWER, BakedBoneObb.BONE_LEFT_FOOT,
                lodSet.hasLeftFoot() ? this.leftFootXDeg : 0.0F,
                lodSet.hasLeftFoot() ? this.leftFootZDeg : 0.0F
        );

        // 9~10 & 12. 右腿（大腿 + 小腿 + 独立脚踝）
        float rLegUpX = lodSet.hasRightLegLower()
                ? this.rightLegUpXDeg
                : computeSingleSegmentPitchDeg(this.rightLegUpXDeg, this.rightLegLowXDeg,
                        align.legUpperLenPx(), align.legLowerLenPx());
        buildLimbChain(
                outMatrices,
                mPelvis, pelvisPivot,
                pivots,
                BakedBoneObb.BONE_RIGHT_LEG_UPPER, BakedBoneObb.BONE_RIGHT_LEG_LOWER,
                rLegUpX, -this.rightLegUpYDeg, this.rightLegUpZDeg,
                lodSet.hasRightLegLower() ? this.rightLegLowXDeg : 0.0F
        );
        buildFootMatrix(
                outMatrices, pivots,
                BakedBoneObb.BONE_RIGHT_LEG_LOWER, BakedBoneObb.BONE_RIGHT_FOOT,
                lodSet.hasRightFoot() ? this.rightFootXDeg : 0.0F,
                lodSet.hasRightFoot() ? this.rightFootZDeg : 0.0F
        );
    }

    private static void buildLimbChain(
            Matrix4f[] outMatrices,
            Matrix4f parentMat,
            Vector3f parentPivot,
            Vector3f[] pivots,
            int upperIdx,
            int lowerIdx,
            float upperRotXDeg,
            float upperRotYDeg,
            float upperRotZDeg,
            float lowerRotXDeg
    ) {
        Vector3f upPivot = pivots[upperIdx];
        Matrix4f mUp = outMatrices[upperIdx];
        mUp.set(parentMat);
        mUp.translate(
                upPivot.x - parentPivot.x,
                upPivot.y - parentPivot.y,
                upPivot.z - parentPivot.z
        );
        applyZyxDeg(mUp, upperRotXDeg, upperRotYDeg, upperRotZDeg);

        Vector3f lowPivot = pivots[lowerIdx];
        Matrix4f mLow = outMatrices[lowerIdx];
        mLow.set(mUp);
        mLow.translate(
                lowPivot.x - upPivot.x,
                lowPivot.y - upPivot.y,
                lowPivot.z - upPivot.z
        );
        if (Math.abs(lowerRotXDeg) > 1.0E-3F) {
            mLow.rotateX(lowerRotXDeg * Mth.DEG_TO_RAD);
        }
    }

    private static void buildFootMatrix(
            Matrix4f[] outMatrices,
            Vector3f[] pivots,
            int legLowerIdx,
            int footIdx,
            float footRotXDeg,
            float footRotZDeg
    ) {
        Vector3f lowerPivot = pivots[legLowerIdx];
        Vector3f footPivot = pivots[footIdx];
        Matrix4f mFoot = outMatrices[footIdx];
        mFoot.set(outMatrices[legLowerIdx]);
        mFoot.translate(
                footPivot.x - lowerPivot.x,
                footPivot.y - lowerPivot.y,
                footPivot.z - lowerPivot.z
        );
        applyZyxDeg(mFoot, footRotXDeg, 0.0F, footRotZDeg);
    }

    private static void applyZyxDeg(Matrix4f mat, float rotXDeg, float rotYDeg, float rotZDeg) {
        if (Math.abs(rotZDeg) > 1.0E-3F) {
            mat.rotateZ(rotZDeg * Mth.DEG_TO_RAD);
        }
        if (Math.abs(rotYDeg) > 1.0E-3F) {
            mat.rotateY(rotYDeg * Mth.DEG_TO_RAD);
        }
        if (Math.abs(rotXDeg) > 1.0E-3F) {
            mat.rotateX(rotXDeg * Mth.DEG_TO_RAD);
        }
    }

    private static float computeSingleSegmentPitchDeg(
            float upperRotXDeg,
            float lowerRotXDeg,
            float upperLenPx,
            float lowerLenPx
    ) {
        if (Math.abs(lowerRotXDeg) < 1.0E-3F) {
            return upperRotXDeg;
        }
        float lowerRad = lowerRotXDeg * Mth.DEG_TO_RAD;
        float chordOffsetDeg = (float) (Math.atan2(
                lowerLenPx * Math.sin(lowerRad),
                upperLenPx + lowerLenPx * Math.cos(lowerRad)
        ) * Mth.RAD_TO_DEG);
        return upperRotXDeg + chordOffsetDeg;
    }
}
