package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;

import work.wstudio.gtsandbox.model.GiantessRigProportions;

/**
 * 纯客户端高帧率姿态平滑与次级物理引擎（零 net.minecraft.client.* 依赖，安全驻留于实体实例中）：
 * <ol>
 *   <li>将 20 TPS 的服务端同步关节角先按 {@code partialTick} 线性内插消除阶梯，再通过
 *       <b>帧率无关解析临界阻尼滤波器（Exact Analytic Critically-Damped Spring）</b>
 *       打磨 50ms 拐点与偶发同步微抖动，解锁 60 / 120 / 144 / 240+ FPS 原生满帧丝滑；</li>
 *   <li>以 {@code entity.tickCount + partialTick} 作为单调游戏时间轴，天然免疫 ESC 暂停漂移、
 *       多实体串台与同帧重复渲染（阴影/镜像 Pass）的重复推进问题；</li>
 *   <li>基于渲染帧真实位移/角速度/重心起伏，驱动秦弦等动漫模型的马尾、呆毛、侧发、后发、
 *       刘海与百褶裙次级弹性物理（纯视觉增强，不影响服务端 21 固体碰撞箱）。</li>
 * </ol>
 */
public final class GiantessClientPoseSmoother {

    public static final int CH_PELVIS_OFFSET = 0;
    public static final int CH_PELVIS_SHIFT_X = 1;
    public static final int CH_TORSO_PITCH = 2;
    public static final int CH_TORSO_ROLL = 3;
    public static final int CH_HEAD_WATCH_WEIGHT = 4;
    public static final int CH_HEAD_WATCH_PITCH = 5;
    public static final int CH_HEAD_WATCH_YAW = 6;
    public static final int CH_HEAD_REL_YAW = 7;
    public static final int CH_HEAD_PITCH = 8;

    public static final int CH_L_LEG_UP_X = 9;
    public static final int CH_L_LEG_UP_Y = 10;
    public static final int CH_L_LEG_UP_Z = 11;
    public static final int CH_L_LEG_LOW_X = 12;

    public static final int CH_R_LEG_UP_X = 13;
    public static final int CH_R_LEG_UP_Y = 14;
    public static final int CH_R_LEG_UP_Z = 15;
    public static final int CH_R_LEG_LOW_X = 16;

    public static final int CH_L_ARM_UP_X = 17;
    public static final int CH_L_ARM_UP_Y = 18;
    public static final int CH_L_ARM_UP_Z = 19;
    public static final int CH_L_ARM_LOW_X = 20;

    public static final int CH_R_ARM_UP_X = 21;
    public static final int CH_R_ARM_UP_Y = 22;
    public static final int CH_R_ARM_UP_Z = 23;
    public static final int CH_R_ARM_LOW_X = 24;

    public static final int CH_L_FOOT_GROUND_W = 25;
    public static final int CH_R_FOOT_GROUND_W = 26;
    public static final int CH_L_FOOT_SWING_PITCH = 27;
    public static final int CH_R_FOOT_SWING_PITCH = 28;

    // ==================== Block 1 新增完整人体扭转 DoF 通道（14） ====================
    public static final int CH_PELVIS_SHIFT_Z = 29;
    public static final int CH_PELVIS_PITCH = 30;
    public static final int CH_PELVIS_YAW = 31;
    public static final int CH_PELVIS_ROLL = 32;
    public static final int CH_TORSO_YAW = 33;
    public static final int CH_HEAD_ROLL = 34;

    public static final int CH_L_FOOT_YAW = 35;
    public static final int CH_L_FOOT_ROLL = 36;
    public static final int CH_R_FOOT_YAW = 37;
    public static final int CH_R_FOOT_ROLL = 38;

    public static final int CH_L_HAND_X = 39;
    public static final int CH_L_HAND_Y = 40;
    public static final int CH_L_HAND_Z = 41;
    public static final int CH_R_HAND_X = 42;
    public static final int CH_R_HAND_Y = 43;
    public static final int CH_R_HAND_Z = 44;

    // ==================== 可选脚掌俯仰与扩展细节骨通道（10） ====================
    public static final int CH_L_FOOT_ACTION_PITCH = 45;
    public static final int CH_R_FOOT_ACTION_PITCH = 46;
    public static final int CH_BREAST_X = 47;
    public static final int CH_BREAST_Y = 48;
    public static final int CH_BREAST_Z = 49;
    public static final int CH_VULVA_X = 50;
    public static final int CH_VULVA_Y = 51;
    public static final int CH_VULVA_Z = 52;
    public static final int CH_VULVA_LEFT_Z = 53;
    public static final int CH_VULVA_RIGHT_Z = 54;

    private static final int CHANNEL_COUNT = 55;

    /**
     * 主骨骼临界阻尼自然频率（rad/s）：
     * 44 rad/s 对应约 22ms 响应时间（不到半个 tick），零肉眼延迟、绝不超调，
     * 同时把 20Hz 折线拐角与偶发 1-tick 同步抖动彻底磨平为 C² 光滑曲线。
     */
    private static final float MAIN_OMEGA = 44.0F;

    /**
     * 骨盆与着地支撑腿高频临界阻尼自然频率（rad/s）：
     * 82 rad/s 对应约 12ms 极速响应（零超调），确保承重支撑脚紧钉世界坐标落点不产生渲染帧滑步发漂。
     */
    private static final float STANCE_OMEGA = 82.0F;

    private final float[] prevTick = new float[CHANNEL_COUNT];
    private final float[] currTick = new float[CHANNEL_COUNT];
    private final float[] smoothVal = new float[CHANNEL_COUNT];
    private final float[] smoothVel = new float[CHANNEL_COUNT];

    private boolean tickInitialized = false;
    private boolean renderInitialized = false;
    private double lastRenderAnimTick = -1.0D;

    // 渲染帧连续运动状态采样（用于驱动高帧率头发/马尾/裙摆次级物理）
    private double lastWorldX = 0.0D;
    private double lastWorldY = 0.0D;
    private double lastWorldZ = 0.0D;
    private float lastBodyYawDeg = 0.0F;
    private float lastHeadYawDeg = 0.0F;
    private float lastPelvisPx = 0.0F;

    private float filteredFwdVel = 0.0F;
    private float filteredSideVel = 0.0F;
    private float filteredVertVel = 0.0F;
    private float filteredYawVel = 0.0F;
    private float filteredHeadYawVel = 0.0F;

    // 次级弹簧状态（阻尼欠阻尼二阶弹簧，自带克制自然的余震回摆）
    private final SecondarySpring ponytailPitch = new SecondarySpring();
    private final SecondarySpring ponytailRoll = new SecondarySpring();
    private final SecondarySpring ahogePitch = new SecondarySpring();
    private final SecondarySpring ahogeRoll = new SecondarySpring();
    private final SecondarySpring backHairPitch = new SecondarySpring();
    private final SecondarySpring sideHairRoll = new SecondarySpring();
    private final SecondarySpring bangsPitch = new SecondarySpring();
    private final SecondarySpring skirtPitch = new SecondarySpring();
    private final SecondarySpring skirtRoll = new SecondarySpring();

    // 灵动 3 节鼠尾与双耳次级弹簧链（60~240Hz 满帧有机律动 + 姿态自适应 + 转身/步态惯性拖尾）
    private final SecondarySpring tail1Pitch = new SecondarySpring();
    private final SecondarySpring tail1Yaw = new SecondarySpring();
    private final SecondarySpring tail2Pitch = new SecondarySpring();
    private final SecondarySpring tail2Yaw = new SecondarySpring();
    private final SecondarySpring tail3Pitch = new SecondarySpring();
    private final SecondarySpring tail3Yaw = new SecondarySpring();
    private final SecondarySpring tail3Roll = new SecondarySpring();
    private final SecondarySpring earLeftPitch = new SecondarySpring();
    private final SecondarySpring earLeftRoll = new SecondarySpring();
    private final SecondarySpring earRightPitch = new SecondarySpring();
    private final SecondarySpring earRightRoll = new SecondarySpring();

    private float secondaryTimeSec = 0.0F;
    private float gazeEngagement = 0.0F;
    private float gazeAttentionYawNorm = 0.0F;

    private static final class SecondarySpring {
        float val = 0.0F;
        float vel = 0.0F;

        /**
         * 欠阻尼二阶弹簧半隐式子步积分（固定最高 4ms 子步，60~360Hz 全帧率绝对稳定）。
         */
        void step(float target, float stiffness, float damping, float dtSec, float clampAbs) {
            float remaining = dtSec;
            while (remaining > 1.0E-5F) {
                float h = Math.min(remaining, 0.004F);
                float acc = (target - this.val) * stiffness - this.vel * damping;
                this.vel += acc * h;
                this.val += this.vel * h;
                remaining -= h;
            }
            if (this.val > clampAbs) {
                this.val = clampAbs;
                if (this.vel > 0.0F) {
                    this.vel *= -0.25F;
                }
            } else if (this.val < -clampAbs) {
                this.val = -clampAbs;
                if (this.vel < 0.0F) {
                    this.vel *= -0.25F;
                }
            }
        }

        void reset() {
            this.val = 0.0F;
            this.vel = 0.0F;
        }
    }

    /**
     * 每客户端逻辑 tick（20Hz）在 {@code GiantessDummyEntity.aiStep()} 末尾调用一次，
     * 滚动保存上一 tick 与当前 tick 的同步姿态快照。
     */
    public void sampleClientTick(GiantessDummyEntity entity) {
        if (!this.tickInitialized) {
            this.readChannelsInto(entity, this.currTick);
            System.arraycopy(this.currTick, 0, this.prevTick, 0, CHANNEL_COUNT);
            System.arraycopy(this.currTick, 0, this.smoothVal, 0, CHANNEL_COUNT);
            for (int i = 0; i < CHANNEL_COUNT; i++) {
                this.smoothVel[i] = 0.0F;
            }
            this.tickInitialized = true;
            return;
        }
        System.arraycopy(this.currTick, 0, this.prevTick, 0, CHANNEL_COUNT);
        this.readChannelsInto(entity, this.currTick);
        // 满力 360° 抡圆投掷收尾回绕右臂 X 角（±360° 等价角）时同步平移历史与平滑态，避免客户端倒转甩回
        float armDelta = this.currTick[CH_R_ARM_UP_X] - this.prevTick[CH_R_ARM_UP_X];
        if (Math.abs(armDelta) > 180.0F) {
            float shift = Math.round(armDelta / 360.0F) * 360.0F;
            this.prevTick[CH_R_ARM_UP_X] += shift;
            this.smoothVal[CH_R_ARM_UP_X] += shift;
        }
    }

    /**
     * 当实体发生远距离传送或重置时立即对齐快照，避免产生多余拉丝拖尾。
     */
    public void snapToEntity(GiantessDummyEntity entity) {
        this.readChannelsInto(entity, this.currTick);
        System.arraycopy(this.currTick, 0, this.prevTick, 0, CHANNEL_COUNT);
        System.arraycopy(this.currTick, 0, this.smoothVal, 0, CHANNEL_COUNT);
        for (int i = 0; i < CHANNEL_COUNT; i++) {
            this.smoothVel[i] = 0.0F;
        }
        this.tickInitialized = true;
        this.renderInitialized = false;
        this.showcaseMode = -1;
        this.resetSecondarySprings();
    }

    private void resetSecondarySprings() {
        this.filteredFwdVel = 0.0F;
        this.filteredSideVel = 0.0F;
        this.filteredVertVel = 0.0F;
        this.filteredYawVel = 0.0F;
        this.filteredHeadYawVel = 0.0F;
        this.ponytailPitch.reset();
        this.ponytailRoll.reset();
        this.ahogePitch.reset();
        this.ahogeRoll.reset();
        this.backHairPitch.reset();
        this.sideHairRoll.reset();
        this.bangsPitch.reset();
        this.skirtPitch.reset();
        this.skirtRoll.reset();
        this.tail1Pitch.reset();
        this.tail1Yaw.reset();
        this.tail2Pitch.reset();
        this.tail2Yaw.reset();
        this.tail3Pitch.reset();
        this.tail3Yaw.reset();
        this.tail3Roll.reset();
        this.earLeftPitch.reset();
        this.earLeftRoll.reset();
        this.earRightPitch.reset();
        this.earRightRoll.reset();
    }

    private void readChannelsInto(GiantessDummyEntity e, float[] out) {
        out[CH_PELVIS_OFFSET] = e.getPelvisOffsetPx();
        out[CH_PELVIS_SHIFT_X] = e.getPelvisShiftXPx();
        out[CH_TORSO_PITCH] = e.getTorsoPitchDeg();
        out[CH_TORSO_ROLL] = e.getTorsoRollDeg();
        out[CH_HEAD_WATCH_WEIGHT] = e.getHeadWatchWeight();
        out[CH_HEAD_WATCH_PITCH] = e.getHeadWatchPitchDeg();
        out[CH_HEAD_WATCH_YAW] = e.getHeadWatchYawDeg();
        float syncedBodyYaw = e.getSyncedBodyYawDeg();
        float syncedHeadYaw = e.getSyncedHeadYawDeg();
        float syncedHeadPitch = e.getSyncedHeadPitchDeg();
        float bodyYaw = Float.isNaN(syncedBodyYaw) ? e.yBodyRot : syncedBodyYaw;
        float headYaw = Float.isNaN(syncedHeadYaw) ? e.yHeadRot : syncedHeadYaw;
        float headPitch = Float.isNaN(syncedHeadPitch) ? e.getXRot() : syncedHeadPitch;
        out[CH_HEAD_REL_YAW] = Mth.clamp(Mth.wrapDegrees(headYaw - bodyYaw), -75.0F, 75.0F);
        out[CH_HEAD_PITCH] = Mth.clamp(headPitch, -65.0F, 65.0F);

        out[CH_L_LEG_UP_X] = e.getLeftLegUpperRotX();
        out[CH_L_LEG_UP_Y] = e.getLeftLegUpperRotY();
        out[CH_L_LEG_UP_Z] = e.getLeftLegUpperRotZ();
        out[CH_L_LEG_LOW_X] = e.getLeftLegLowerRotX();

        out[CH_R_LEG_UP_X] = e.getRightLegUpperRotX();
        out[CH_R_LEG_UP_Y] = e.getRightLegUpperRotY();
        out[CH_R_LEG_UP_Z] = e.getRightLegUpperRotZ();
        out[CH_R_LEG_LOW_X] = e.getRightLegLowerRotX();

        out[CH_L_ARM_UP_X] = e.getLeftArmIkUpperRotX();
        out[CH_L_ARM_UP_Y] = e.getLeftArmIkUpperRotY();
        out[CH_L_ARM_UP_Z] = e.getLeftArmUpperRotZ();
        out[CH_L_ARM_LOW_X] = e.getLeftArmIkLowerRotX();

        out[CH_R_ARM_UP_X] = e.getRightArmIkUpperRotX();
        out[CH_R_ARM_UP_Y] = e.getRightArmIkUpperRotY();
        out[CH_R_ARM_UP_Z] = e.getRightArmUpperRotZ();
        out[CH_R_ARM_LOW_X] = e.getRightArmIkLowerRotX();

        out[CH_L_FOOT_GROUND_W] = e.getLeftFootGroundWeight();
        out[CH_R_FOOT_GROUND_W] = e.getRightFootGroundWeight();
        out[CH_L_FOOT_SWING_PITCH] = e.getLeftFootSwingPitchDeg();
        out[CH_R_FOOT_SWING_PITCH] = e.getRightFootSwingPitchDeg();

        out[CH_PELVIS_SHIFT_Z] = e.getPelvisShiftZPx();
        out[CH_PELVIS_PITCH] = e.getPelvisPitchDeg();
        out[CH_PELVIS_YAW] = e.getPelvisYawDeg();
        out[CH_PELVIS_ROLL] = e.getPelvisRollDeg();
        out[CH_TORSO_YAW] = e.getTorsoYawDeg();
        out[CH_HEAD_ROLL] = e.getHeadRollDeg();

        out[CH_L_FOOT_YAW] = e.getLeftFootYawDeg();
        out[CH_L_FOOT_ROLL] = e.getLeftFootRollDeg();
        out[CH_R_FOOT_YAW] = e.getRightFootYawDeg();
        out[CH_R_FOOT_ROLL] = e.getRightFootRollDeg();

        out[CH_L_HAND_X] = e.getLeftHandRotXDeg();
        out[CH_L_HAND_Y] = e.getLeftHandRotYDeg();
        out[CH_L_HAND_Z] = e.getLeftHandRotZDeg();
        out[CH_R_HAND_X] = e.getRightHandRotXDeg();
        out[CH_R_HAND_Y] = e.getRightHandRotYDeg();
        out[CH_R_HAND_Z] = e.getRightHandRotZDeg();

        out[CH_L_FOOT_ACTION_PITCH] = e.getLeftFootActionPitchDeg();
        out[CH_R_FOOT_ACTION_PITCH] = e.getRightFootActionPitchDeg();
        out[CH_BREAST_X] = e.getBreastRotXDeg();
        out[CH_BREAST_Y] = e.getBreastRotYDeg();
        out[CH_BREAST_Z] = e.getBreastRotZDeg();
        out[CH_VULVA_X] = e.getVulvaRotXDeg();
        out[CH_VULVA_Y] = e.getVulvaRotYDeg();
        out[CH_VULVA_Z] = e.getVulvaRotZDeg();
        out[CH_VULVA_LEFT_Z] = e.getVulvaLeftRotZDeg();
        out[CH_VULVA_RIGHT_Z] = e.getVulvaRightRotZDeg();
    }

    // ==================== 模型画廊演示动画预设（纯客户端预览实体驱动） ====================
    public static final int DEMO_IDLE = 0;
    public static final int DEMO_WALK = 1;
    public static final int DEMO_RUN = 2;
    public static final int DEMO_WAVE = 3;
    public static final int DEMO_SIT = 4;
    public static final int DEMO_SLEEP = 5;
    public static final int DEMO_COUNT = 6;

    /**
     * 每渲染帧在 {@code GiantessDummyModel.setCustomAnimations(...)} 入口调用一次，
     * 将全骨骼姿态与次级物理推进到当前渲染帧精确时刻 {@code tickCount + partialTick}。
     */
    public void advanceToRenderFrame(GiantessDummyEntity entity, float partialTick) {
        if (entity.isClientPreviewDummy()) {
            return;
        }
        if (!this.tickInitialized) {
            this.sampleClientTick(entity);
        }

        float pt = Mth.clamp(partialTick, 0.0F, 1.0F);
        double animTick = entity.tickCount + (double) pt;

        double interpX = Mth.lerp(pt, entity.xo, entity.getX());
        double interpY = Mth.lerp(pt, entity.yo, entity.getY());
        double interpZ = Mth.lerp(pt, entity.zo, entity.getZ());
        float interpBodyYaw = Mth.rotLerp(pt, entity.yBodyRotO, entity.yBodyRot);

        if (!this.renderInitialized) {
            for (int i = 0; i < CHANNEL_COUNT; i++) {
                this.smoothVal[i] = Mth.lerp(pt, this.prevTick[i], this.currTick[i]);
                this.smoothVel[i] = 0.0F;
            }
            this.lastRenderAnimTick = animTick;
            this.lastWorldX = interpX;
            this.lastWorldY = interpY;
            this.lastWorldZ = interpZ;
            this.lastBodyYawDeg = interpBodyYaw;
            this.lastHeadYawDeg = this.smoothVal[CH_HEAD_REL_YAW];
            this.lastPelvisPx = this.smoothVal[CH_PELVIS_OFFSET];
            this.renderInitialized = true;
            return;
        }

        double deltaTicks = animTick - this.lastRenderAnimTick;
        // 暂停（ESC）或同一帧重复 Pass 渲染：严格保持原值，绝不重复步进
        if (deltaTicks <= 1.0E-5D) {
            return;
        }
        // 长时间离开视野后重新出现：直接对齐，避免大幅甩动
        if (deltaTicks > 12.0D) {
            this.snapToEntity(entity);
            this.advanceToRenderFrame(entity, pt);
            return;
        }

        float dtSec = (float) Math.min(deltaTicks * 0.05D, 0.05D);
        this.lastRenderAnimTick = animTick;

        // 1. 全 29 通道：partialTick 内插 + 分通道解析临界阻尼微滤（骨盆与着地支撑腿使用高频锁地阻尼消除滑步发漂）
        float mainExp = (float) Math.exp(-MAIN_OMEGA * dtSec);
        float stanceExp = (float) Math.exp(-STANCE_OMEGA * dtSec);
        boolean leftLegStance = this.currTick[CH_L_FOOT_GROUND_W] >= 0.85F;
        boolean rightLegStance = this.currTick[CH_R_FOOT_GROUND_W] >= 0.85F;
        for (int i = 0; i < CHANNEL_COUNT; i++) {
            float omega = resolveChannelOmega(i, leftLegStance, rightLegStance);
            float exp = (omega == STANCE_OMEGA) ? stanceExp : mainExp;
            float target = Mth.lerp(pt, this.prevTick[i], this.currTick[i]);
            float x = this.smoothVal[i] - target;
            float v = this.smoothVel[i];
            float temp = v + omega * x;
            this.smoothVal[i] = target + (x + temp * dtSec) * exp;
            this.smoothVel[i] = (v - temp * omega * dtSec) * exp;
        }

        // 2. 计算按体型归一化的满帧局部速度与角速度，驱动发丝与裙摆次级弹性物理
        float scale = Math.max(2.0F, entity.getGiantessScale());
        double dx = interpX - this.lastWorldX;
        double dy = interpY - this.lastWorldY;
        double dz = interpZ - this.lastWorldZ;

        // 防止瞬移帧冲爆弹簧
        if (dx * dx + dy * dy + dz * dz > (double) (scale * scale * 2.0F)) {
            this.lastWorldX = interpX;
            this.lastWorldY = interpY;
            this.lastWorldZ = interpZ;
            this.lastBodyYawDeg = interpBodyYaw;
            this.lastHeadYawDeg = this.smoothVal[CH_HEAD_REL_YAW];
            this.lastPelvisPx = this.smoothVal[CH_PELVIS_OFFSET];
            this.resetSecondarySprings();
            return;
        }

        float invDt = 1.0F / Math.max(dtSec, 0.002F);
        float vxWorld = (float) (dx * invDt);
        float vyWorld = (float) (dy * invDt);
        float vzWorld = (float) (dz * invDt);

        // 实体前向单位向量 (forward = (-sin(yaw), 0, cos(yaw)))，右向单位向量 (right = (-cos(yaw), 0, -sin(yaw)))
        float yawRad = interpBodyYaw * Mth.DEG_TO_RAD;
        float fwdX = -Mth.sin(yawRad);
        float fwdZ = Mth.cos(yawRad);
        float leftX = Mth.cos(yawRad);
        float leftZ = Mth.sin(yawRad);

        // 按体型归一化的运动速度（单位：身高倍率/秒，使 5x 与 50x 飘动比例完全一致）
        float normScale = Math.max(3.5F, scale * 0.45F);
        float rawFwd = Mth.clamp((vxWorld * fwdX + vzWorld * fwdZ) / normScale, -2.2F, 2.2F);
        float rawSide = Mth.clamp((vxWorld * leftX + vzWorld * leftZ) / normScale, -2.0F, 2.0F);
        float pelvisVelPx = (this.smoothVal[CH_PELVIS_OFFSET] - this.lastPelvisPx) * invDt;
        float rawVert = Mth.clamp(vyWorld / normScale + pelvisVelPx * 0.09F, -2.5F, 2.5F);

        float rawYawVel = Mth.clamp(Mth.wrapDegrees(interpBodyYaw - this.lastBodyYawDeg) * invDt, -140.0F, 140.0F);
        float curHeadRelYaw = this.smoothVal[CH_HEAD_REL_YAW];
        float rawHeadYawVel = Mth.clamp((curHeadRelYaw - this.lastHeadYawDeg) * invDt, -160.0F, 160.0F);

        this.lastWorldX = interpX;
        this.lastWorldY = interpY;
        this.lastWorldZ = interpZ;
        this.lastBodyYawDeg = interpBodyYaw;
        this.lastHeadYawDeg = curHeadRelYaw;
        this.lastPelvisPx = this.smoothVal[CH_PELVIS_OFFSET];

        int posture = entity.getPosture();
        boolean sleeping = entity.areEyesClosed() || posture == GiantessDummyEntity.POSTURE_CURL_SLEEP;
        boolean holding = entity.getGrabState() != GiantessDummyEntity.GRAB_IDLE;
        float seedOffset = (entity.getId() & 0x3FF) * 0.71F;
        this.advanceSecondary(dtSec, scale, rawFwd, rawSide, rawVert, rawYawVel, rawHeadYawVel,
                posture, sleeping, holding, seedOffset);
    }

    private void advanceSecondary(float dtSec, float scale, float rawFwd, float rawSide, float rawVert,
                                  float rawYawVel, float rawHeadYawVel,
                                  int posture, boolean sleeping, boolean holding, float seedOffset) {
        this.secondaryTimeSec += dtSec;
        float velAlpha = 1.0F - (float) Math.exp(-16.0F * dtSec);
        this.filteredFwdVel = Mth.lerp(velAlpha, this.filteredFwdVel, rawFwd);
        this.filteredSideVel = Mth.lerp(velAlpha, this.filteredSideVel, rawSide);
        this.filteredVertVel = Mth.lerp(velAlpha, this.filteredVertVel, rawVert);
        this.filteredYawVel = Mth.lerp(velAlpha, this.filteredYawVel, rawYawVel);
        this.filteredHeadYawVel = Mth.lerp(velAlpha, this.filteredHeadYawVel, rawHeadYawVel);

        // 体型越大，发丝和布料惯性越厚重沉稳（固有频率略降，更具千吨级空气动力学厚重感）
        float sizeT = BipedalGaitController.massFactor(scale);
        float freqMul = Mth.lerp(sizeT, 1.0F, 0.68F);
        float totalTurnVel = this.filteredYawVel + this.filteredHeadYawVel * 0.85F;
        float torsoPitch = this.smoothVal[CH_TORSO_PITCH];
        float torsoRoll = this.smoothVal[CH_TORSO_ROLL];

        // 黄金右手系校验（模型 +X=左, +Y=上, +Z=后, -Z=前）：
        // - 向下垂挂的骨骼（马尾/后发/侧发/裙摆）：向后扬起 = -rotX，向前甩 = +rotX；向左甩 = -rotZ，向右甩 = +rotZ
        // - 向上伸展的骨骼（躯干/头/呆毛）：向后弯 = +rotX，向前倾 = -rotX；向左歪 = +rotZ，向右歪 = -rotZ

        // 高马尾（左后侧高束，跑步时随骨盆弹跳与前进风速优雅扬起，克制在 ±25° 内绝不穿模）
        float ptTargetPitch = Mth.clamp(
                -this.filteredFwdVel * 11.5F + this.filteredVertVel * 7.8F - torsoPitch * 0.24F,
                -24.0F, 14.0F);
        float ptTargetRoll = Mth.clamp(
                -totalTurnVel * 0.14F - this.filteredSideVel * 7.0F - torsoRoll * 0.28F,
                -22.0F, 22.0F);
        this.ponytailPitch.step(ptTargetPitch, 54.0F * freqMul, 7.8F * freqMul, dtSec, 25.0F);
        this.ponytailRoll.step(ptTargetRoll, 48.0F * freqMul, 7.4F * freqMul, dtSec, 24.0F);

        // 头顶呆毛（向上伸展，跑步弹跳时俏皮 Q 弹）
        float ahTargetPitch = Mth.clamp(
                this.filteredFwdVel * 9.5F - this.filteredVertVel * 9.2F,
                -17.0F, 20.0F);
        float ahTargetRoll = Mth.clamp(
                totalTurnVel * 0.12F + this.filteredSideVel * 6.0F,
                -18.0F, 18.0F);
        this.ahogePitch.step(ahTargetPitch, 74.0F * freqMul, 7.4F * freqMul, dtSec, 21.0F);
        this.ahogeRoll.step(ahTargetRoll, 70.0F * freqMul, 7.2F * freqMul, dtSec, 20.0F);

        // 后发（奔跑前进优雅向后扬起 + 落地微弹，限幅 [-16°, +5°] 绝不穿入后背）
        float backTargetPitch = Mth.clamp(
                -this.filteredFwdVel * 7.5F + this.filteredVertVel * 4.5F - torsoPitch * 0.16F,
                -16.0F, 5.0F);
        this.backHairPitch.step(backTargetPitch, 60.0F * freqMul, 9.2F * freqMul, dtSec, 16.0F);

        // 鬓角侧发（随转身角速度与身体侧倾轻柔垂摆，限幅 ±11°）
        float sideTargetRoll = Mth.clamp(
                -totalTurnVel * 0.088F - this.filteredSideVel * 4.5F - torsoRoll * 0.24F,
                -10.5F, 10.5F);
        this.sideHairRoll.step(sideTargetRoll, 64.0F * freqMul, 10.0F * freqMul, dtSec, 11.0F);

        // 刘海（极克制微颤，绝不穿模遮眼）
        float bangsTargetPitch = Mth.clamp(
                -this.filteredFwdVel * 1.8F + this.filteredVertVel * 2.4F,
                -4.0F, 4.0F);
        this.bangsPitch.step(bangsTargetPitch, 80.0F * freqMul, 12.0F * freqMul, dtSec, 4.5F);

        // 百褶裙空气惯性（跑步时后裙自然向后微扬、落地弹颤，幅度克制绝不翻飞）
        float skTargetPitch = Mth.clamp(
                -this.filteredFwdVel * 6.0F + this.filteredVertVel * 3.8F,
                -12.5F, 5.0F);
        float skTargetRoll = Mth.clamp(
                -this.filteredYawVel * 0.060F - this.filteredSideVel * 3.8F,
                -7.5F, 7.5F);
        this.skirtPitch.step(skTargetPitch, 64.0F * freqMul, 10.2F * freqMul, dtSec, 13.0F);
        this.skirtRoll.step(skTargetRoll, 64.0F * freqMul, 10.2F * freqMul, dtSec, 8.5F);

        // ==================== 3 节灵动鼠尾：有机多频闲时 S 波 + 偶发俏皮甩尾 + 姿态绕侧 + 运动惯性 ====================
        // GeckoLib 右手系 (+Z=后, +X=右, +Y=上)：+rotX 向下垂，-rotX 向上翘；+rotY 向右摆，-rotY 向左摆
        float t = this.secondaryTimeSec + seedOffset;
        float speedAbs = Math.abs(this.filteredFwdVel);
        float moveFactor = Mth.clamp(speedAbs * 0.85F, 0.0F, 1.0F);
        float lively = sleeping ? 0.22F : (1.0F + this.gazeEngagement * 0.34F + (holding ? 0.22F : 0.0F));
        float tailFreqMul = Mth.lerp(sizeT, 1.0F, 0.76F);

        // 非公倍数多谐波 + 周期性俏皮尾尖轻甩包络（绝不机械往复！）
        float waveRate = sleeping ? 0.42F : (0.95F + this.gazeEngagement * 0.28F + moveFactor * 0.42F);
        float ph = t * waveRate;
        float flickCycle = (t * 0.19F) % 1.0F;
        float flickEnv = (!sleeping && flickCycle > 0.72F && flickCycle < 0.92F)
                ? Mth.sin(((flickCycle - 0.72F) / 0.20F) * Mth.PI)
                : 0.0F;
        float flickSign = (Math.sin(t * 0.63F) >= 0.0D) ? 1.0F : -1.0F;
        float tipFlick = flickEnv * flickSign * Mth.sin(t * 14.5F) * 14.0F * (1.0F - moveFactor * 0.5F);

        // 姿态自适应基准弧度（坐姿/卧姿自然绕到身侧，避免僵直戳地）
        float baseP1 = 22.0F;
        float baseP2 = -15.5F;
        float baseP3 = -21.0F;
        float baseY1 = 0.0F;
        float baseY2 = 0.0F;
        float baseY3 = 0.0F;
        if (posture == GiantessDummyEntity.POSTURE_SITTING) {
            baseP1 = 6.0F;
            baseP2 = -10.0F;
            baseP3 = -18.0F;
            baseY1 = 30.0F;
            baseY2 = 26.0F;
            baseY3 = 28.0F;
        } else if (posture == GiantessDummyEntity.POSTURE_CURL_SLEEP) {
            baseP1 = 10.0F;
            baseP2 = -4.0F;
            baseP3 = -8.0F;
            baseY1 = 36.0F;
            baseY2 = 34.0F;
            baseY3 = 36.0F;
        } else if (posture == GiantessDummyEntity.POSTURE_LYING) {
            baseP1 = 8.0F;
            baseP2 = -12.0F;
            baseP3 = -18.0F;
            baseY1 = 22.0F;
            baseY2 = 20.0F;
            baseY3 = 24.0F;
        } else if (posture == GiantessDummyEntity.POSTURE_KNEELING) {
            baseP1 = 15.0F;
            baseP2 = -14.0F;
            baseP3 = -20.0F;
            baseY1 = 14.0F;
            baseY2 = 14.0F;
            baseY3 = 16.0F;
        }

        // 开心/注视玩家时尾巴微微抬高更有精神；行走时自然向后舒展平衡
        float engageLift = sleeping ? 4.0F : -(this.gazeEngagement * 5.5F + (holding ? 3.5F : 0.0F));
        float runStream = -Mth.clamp(this.filteredFwdVel * 7.5F, -6.0F, 13.0F);
        float vertDrag = Mth.clamp(this.filteredVertVel * 6.5F, -14.0F, 14.0F);
        float turnTrail = Mth.clamp(this.filteredYawVel * 0.22F + this.filteredSideVel * 7.5F, -26.0F, 26.0F);

        // 三节行波相位递延（Tail1 -> Tail2 -> Tail3），形成丝滑流畅的 S 形鞭摆
        float sway1 = (Mth.sin(ph * 1.45F) * 14.0F + Mth.sin(ph * 2.55F + 0.9F) * 4.5F) * lively;
        float sway2 = (Mth.sin(ph * 1.45F - 0.85F) * 21.0F + Mth.sin(ph * 2.55F + 0.1F) * 7.5F) * lively + tipFlick * 0.45F;
        float sway3 = (Mth.sin(ph * 1.45F - 1.70F) * 28.0F + Mth.sin(ph * 2.55F - 0.8F) * 10.5F) * lively + tipFlick;

        float bob1 = (Mth.sin(ph * 0.92F + 0.4F) * 4.5F + Mth.sin(ph * 2.10F) * 2.0F) * lively;
        float bob2 = (Mth.sin(ph * 0.92F - 0.65F) * 7.5F + Mth.sin(ph * 2.10F - 0.7F) * 3.5F) * lively - Math.abs(tipFlick) * 0.25F;
        float bob3 = (Mth.sin(ph * 0.92F - 1.45F) * 11.0F + Mth.sin(ph * 2.10F - 1.5F) * 5.0F) * lively - Math.abs(tipFlick) * 0.45F;

        float t1PitchTarget = Mth.clamp(baseP1 + engageLift + runStream + vertDrag * 0.55F + bob1 - torsoPitch * 0.20F, -18.0F, 42.0F);
        float t1YawTarget = Mth.clamp(baseY1 + sway1 + turnTrail * 0.65F, -48.0F, 48.0F);
        float t2PitchTarget = Mth.clamp(baseP2 - engageLift * 0.35F + runStream * 0.30F + vertDrag * 0.75F + bob2, -38.0F, 26.0F);
        float t2YawTarget = Mth.clamp(baseY2 + sway2 + turnTrail * 0.95F, -58.0F, 58.0F);
        float t3PitchTarget = Mth.clamp(baseP3 - engageLift * 0.45F + vertDrag * 0.95F + bob3, -46.0F, 32.0F);
        float t3YawTarget = Mth.clamp(baseY3 + sway3 + turnTrail * 1.25F, -68.0F, 68.0F);
        float t3RollTarget = Mth.clamp((sway3 - sway1) * 0.32F + turnTrail * 0.35F, -24.0F, 24.0F);

        this.tail1Pitch.step(t1PitchTarget, 48.0F * tailFreqMul, 7.6F * tailFreqMul, dtSec, 44.0F);
        this.tail1Yaw.step(t1YawTarget, 42.0F * tailFreqMul, 6.8F * tailFreqMul, dtSec, 50.0F);
        this.tail2Pitch.step(t2PitchTarget, 40.0F * tailFreqMul, 6.4F * tailFreqMul, dtSec, 40.0F);
        this.tail2Yaw.step(t2YawTarget, 34.0F * tailFreqMul, 5.6F * tailFreqMul, dtSec, 60.0F);
        this.tail3Pitch.step(t3PitchTarget, 34.0F * tailFreqMul, 5.4F * tailFreqMul, dtSec, 48.0F);
        this.tail3Yaw.step(t3YawTarget, 28.0F * tailFreqMul, 4.8F * tailFreqMul, dtSec, 70.0F);
        this.tail3Roll.step(t3RollTarget, 32.0F * tailFreqMul, 5.8F * tailFreqMul, dtSec, 26.0F);

        // ==================== 灵动板状鼠耳：非对称轻抖 + 注视微竖 + 步态惯性微弹 ====================
        // GeckoLib 右手系：LeftEar(-X) +rotZ 向外压 / -rotZ 竖起；RightEar(+X) -rotZ 向外压 / +rotZ 竖起；-rotX 向前倾听
        float earPerkPitch = sleeping ? 6.5F : (-this.gazeEngagement * 4.2F - (holding ? 2.0F : 0.0F));
        float earBouncePitch = Mth.clamp(this.filteredFwdVel * 3.2F + this.filteredVertVel * 3.8F, -8.0F, 10.0F);
        float earTurnTilt = Mth.clamp(this.filteredHeadYawVel * 0.045F + this.gazeAttentionYawNorm * 2.4F, -6.0F, 6.0F);

        // 左耳、右耳错峰俏皮微抖（自然非对称，像小动物听见动静一样灵动）
        float leftTwitchCycle = (t * 0.21F + 0.13F) % 1.0F;
        float leftTwitch = (!sleeping && leftTwitchCycle > 0.78F && leftTwitchCycle < 0.89F)
                ? Mth.sin(((leftTwitchCycle - 0.78F) / 0.11F) * Mth.PI * 2.0F) * 6.2F
                : 0.0F;
        float rightTwitchCycle = (t * 0.17F + 0.57F) % 1.0F;
        float rightTwitch = (!sleeping && rightTwitchCycle > 0.82F && rightTwitchCycle < 0.92F)
                ? Mth.sin(((rightTwitchCycle - 0.82F) / 0.10F) * Mth.PI * 2.0F) * 5.2F
                : 0.0F;

        float breathEar = Mth.sin(t * 1.35F) * 1.2F;
        float sleepDroop = sleeping ? 7.5F : 0.0F;
        float gazePerkRoll = sleeping ? 0.0F : (this.gazeEngagement * 3.2F);

        float lEarPitchTarget = Mth.clamp(earPerkPitch + earBouncePitch + breathEar * 0.6F + leftTwitch * 0.28F, -12.0F, 14.0F);
        float rEarPitchTarget = Mth.clamp(earPerkPitch + earBouncePitch + breathEar * 0.6F + rightTwitch * 0.28F, -12.0F, 14.0F);
        float lEarRollTarget = Mth.clamp(sleepDroop - gazePerkRoll + breathEar + leftTwitch - earTurnTilt * 0.45F, -12.0F, 14.0F);
        float rEarRollTarget = Mth.clamp(-sleepDroop + gazePerkRoll - breathEar - rightTwitch - earTurnTilt * 0.45F, -14.0F, 12.0F);

        this.earLeftPitch.step(lEarPitchTarget, 78.0F * freqMul, 9.4F * freqMul, dtSec, 15.0F);
        this.earLeftRoll.step(lEarRollTarget, 84.0F * freqMul, 9.0F * freqMul, dtSec, 16.0F);
        this.earRightPitch.step(rEarPitchTarget, 78.0F * freqMul, 9.4F * freqMul, dtSec, 15.0F);
        this.earRightRoll.step(rEarRollTarget, 84.0F * freqMul, 9.0F * freqMul, dtSec, 16.0F);
    }

    private static float resolveChannelOmega(int channel, boolean leftLegStance, boolean rightLegStance) {
        if (channel == CH_PELVIS_OFFSET || channel == CH_PELVIS_SHIFT_X || channel == CH_PELVIS_SHIFT_Z) {
            return STANCE_OMEGA;
        }
        if (leftLegStance && channel >= CH_L_LEG_UP_X && channel <= CH_L_LEG_LOW_X) {
            return STANCE_OMEGA;
        }
        if (rightLegStance && channel >= CH_R_LEG_UP_X && channel <= CH_R_LEG_LOW_X) {
            return STANCE_OMEGA;
        }
        if (channel == CH_L_FOOT_GROUND_W || channel == CH_R_FOOT_GROUND_W) {
            return STANCE_OMEGA;
        }
        return MAIN_OMEGA;
    }

    public float get(int channel) {
        return this.smoothVal[channel];
    }

    public float getPonytailPitchDeg() {
        return this.ponytailPitch.val;
    }

    public float getPonytailRollDeg() {
        return this.ponytailRoll.val;
    }

    public float getAhogePitchDeg() {
        return this.ahogePitch.val;
    }

    public float getAhogeRollDeg() {
        return this.ahogeRoll.val;
    }

    public float getBackHairPitchDeg() {
        return this.backHairPitch.val;
    }

    public float getSideHairRollDeg() {
        return this.sideHairRoll.val;
    }

    public float getBangsPitchDeg() {
        return this.bangsPitch.val;
    }

    public float getSkirtPitchDeg() {
        return this.skirtPitch.val;
    }

    public float getSkirtRollDeg() {
        return this.skirtRoll.val;
    }

    public void setGazeEngagement(float engagement, float attentionYawNorm) {
        float target = Mth.clamp(engagement, 0.0F, 1.0F);
        this.gazeEngagement = Mth.lerp(0.14F, this.gazeEngagement, target);
        this.gazeAttentionYawNorm = Mth.lerp(0.16F, this.gazeAttentionYawNorm, Mth.clamp(attentionYawNorm, -1.0F, 1.0F));
    }

    public float getTail1PitchDeg() { return this.tail1Pitch.val; }
    public float getTail1YawDeg() { return this.tail1Yaw.val; }
    public float getTail2PitchDeg() { return this.tail2Pitch.val; }
    public float getTail2YawDeg() { return this.tail2Yaw.val; }
    public float getTail3PitchDeg() { return this.tail3Pitch.val; }
    public float getTail3YawDeg() { return this.tail3Yaw.val; }
    public float getTail3RollDeg() { return this.tail3Roll.val; }

    public float getEarLeftPitchDeg() { return this.earLeftPitch.val; }
    public float getEarLeftRollDeg() { return this.earLeftRoll.val; }
    public float getEarRightPitchDeg() { return this.earRightPitch.val; }
    public float getEarRightRollDeg() { return this.earRightRoll.val; }

    public float getSecondaryTimeSec() { return this.secondaryTimeSec; }

    private static final float ACTION_BLEND_SECONDS = 0.42F;
    private static final float REST_BLEND_SECONDS = 0.92F;
    private int showcaseMode = -1;
    private double actionStart;
    private float transition;

    /** 预览实体不采集世界 tick，复用双缓冲保存切换瞬间和本帧的完整姿态。 */
    public void applyShowcasePose(double timeSec, int demoMode, float dtSec, GiantessRigProportions rig) {
        float dt = Mth.clamp(dtSec, 0.001F, 0.05F);
        boolean firstFrame = this.showcaseMode < 0;
        if (demoMode != this.showcaseMode) {
            System.arraycopy(this.smoothVal, 0, this.prevTick, 0, CHANNEL_COUNT);
            boolean rest = demoMode == DEMO_SIT || demoMode == DEMO_SLEEP
                    || this.showcaseMode == DEMO_SIT || this.showcaseMode == DEMO_SLEEP;
            this.transition = firstFrame ? 0 : rest ? REST_BLEND_SECONDS : ACTION_BLEND_SECONDS;
            this.actionStart = timeSec;
            this.showcaseMode = demoMode;
        }
        double elapsed = timeSec - this.actionStart;
        GiantessShowcase.sample(this.currTick, demoMode, elapsed, rig);
        float blend = this.transition == 0 ? 1 : GiantessMotion.ease((float) elapsed, 0, this.transition);
        float oldHeight = this.smoothVal[CH_PELVIS_OFFSET];
        float oldShift = this.smoothVal[CH_PELVIS_SHIFT_X];
        float oldYaw = this.showcaseYaw();
        for (int i = 0; i < CHANNEL_COUNT; i++) {
            this.smoothVal[i] = Mth.lerp(blend, this.prevTick[i], this.currTick[i]);
        }
        if (!firstFrame) {
            float forward = demoMode == DEMO_RUN ? 1.85F : demoMode == DEMO_WALK ? 0.78F : 0.0F;
            float vertical = (this.smoothVal[CH_PELVIS_OFFSET] - oldHeight) / dt;
            float side = (this.smoothVal[CH_PELVIS_SHIFT_X] - oldShift) / dt;
            int demoPosture = demoMode == DEMO_SIT ? GiantessDummyEntity.POSTURE_SITTING
                    : demoMode == DEMO_SLEEP ? GiantessDummyEntity.POSTURE_CURL_SLEEP
                    : GiantessDummyEntity.POSTURE_STANDING;
            this.advanceSecondary(dt, GiantessDummyEntity.DEFAULT_SCALE, forward * blend,
                    Mth.clamp(side * 0.08F, -2, 2), Mth.clamp(vertical * 0.09F, -2.5F, 2.5F),
                    0, Mth.clamp((this.showcaseYaw() - oldYaw) / dt, -160, 160),
                    demoPosture, demoMode == DEMO_SLEEP, false, 0.0F);
        }
    }

    private float showcaseYaw() {
        return Mth.lerp(this.smoothVal[CH_HEAD_WATCH_WEIGHT], this.smoothVal[CH_HEAD_REL_YAW],
                -this.smoothVal[CH_HEAD_WATCH_YAW]);
    }
}
