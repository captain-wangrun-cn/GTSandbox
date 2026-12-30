package work.wstudio.gtsandbox.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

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

    private static final int CHANNEL_COUNT = 29;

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

        // 帧率无关低通滤掉传感器噪声，保留顺滑真实惯性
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
    }

    private static float resolveChannelOmega(int channel, boolean leftLegStance, boolean rightLegStance) {
        if (channel == CH_PELVIS_OFFSET || channel == CH_PELVIS_SHIFT_X) {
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

    // 画廊替身按最小倍率绘制，但演示的是默认体型的节奏。
    private static final float SHOWCASE_MASS = BipedalGaitController.massFactor(GiantessDummyEntity.DEFAULT_SCALE);
    private static final double SHOWCASE_STEP_SECONDS = 0.68D;

    private static void poseWalkLeg(float[] target, GiantessRigProportions rig, boolean left,
                                    float stride, float lift, float progress) {
        double length = rig.totalLegLen();
        Vec3 footFromHip = new Vec3(-target[CH_PELVIS_SHIFT_X],
                length * (0.14D * lift - 1.0D) - target[CH_PELVIS_OFFSET], -0.30D * length * stride);
        var leg = GiantessKinematics.solveLeg2BoneIK(Vec3.ZERO, footFromHip, rig.legUpperLen(), rig.legLowerLen(), left);
        target[left ? CH_L_LEG_UP_X : CH_R_LEG_UP_X] = leg.upperRotXDeg();
        target[left ? CH_L_LEG_UP_Z : CH_R_LEG_UP_Z] = leg.upperRotZDeg();
        target[left ? CH_L_LEG_LOW_X : CH_R_LEG_LOW_X] = leg.lowerRotXDeg();
        float[] ankle = BipedalGaitController.walkAnkle(progress);
        target[left ? CH_L_FOOT_GROUND_W : CH_R_FOOT_GROUND_W] = ankle[0];
        target[left ? CH_L_FOOT_SWING_PITCH : CH_R_FOOT_SWING_PITCH] = ankle[1];
    }

    /** 为纯客户端预览实体写入满帧演示动作与次级发丝/裙摆物理。 */
    public void applyShowcasePose(double timeSec, int demoMode, float dtSec, GiantessRigProportions rig) {
        float t = (float) timeSec;
        float dt = Mth.clamp(dtSec, 0.001F, 0.05F);
        float[] target = new float[CHANNEL_COUNT];

        float simFwdVel = 0.0F;
        float simYawVel = 0.0F;
        float simVertVel = 0.0F;

        switch (demoMode) {
            case DEMO_WALK -> {
                double steps = timeSec / SHOWCASE_STEP_SECONDS % 2.0D;
                boolean swingLeft = steps < 1.0D;
                float progress = (float) (swingLeft ? steps : steps - 1.0D);
                float phase = progress * Mth.PI;
                float side = swingLeft ? -1.0F : 1.0F;
                float stride = side * Mth.cos(phase);
                float lift = Mth.sin(phase);
                float support = side * BipedalGaitController.walkSupportWeight(progress);
                target[CH_PELVIS_OFFSET] = -(float) rig.totalLegLen() * (0.022F + 0.055F * stride * stride);
                target[CH_PELVIS_SHIFT_X] = support * 0.46F;
                target[CH_TORSO_PITCH] = -2.0F - 0.6F * stride * stride;
                target[CH_TORSO_ROLL] = support * 1.1F;
                target[CH_HEAD_REL_YAW] = Mth.sin(t * 1.1F) * 6.0F;
                target[CH_HEAD_PITCH] = 2.0F;

                poseWalkLeg(target, rig, true, stride, swingLeft ? lift : 0.0F, swingLeft ? progress : 1.0F);
                poseWalkLeg(target, rig, false, -stride, swingLeft ? 0.0F : lift, swingLeft ? 1.0F : progress);

                float swing = stride * BipedalGaitController.walkArmAmplitude(1.0F, SHOWCASE_MASS);
                target[CH_L_ARM_UP_X] = -swing;
                target[CH_L_ARM_UP_Z] = -BipedalGaitController.WALK_ARM_SPREAD;
                target[CH_L_ARM_LOW_X] = BipedalGaitController.WALK_ELBOW_BEND
                        + Math.max(0.0F, -stride) * BipedalGaitController.WALK_ELBOW_EXTRA;
                target[CH_R_ARM_UP_X] = swing;
                target[CH_R_ARM_UP_Z] = BipedalGaitController.WALK_ARM_SPREAD;
                target[CH_R_ARM_LOW_X] = BipedalGaitController.WALK_ELBOW_BEND
                        + Math.max(0.0F, stride) * BipedalGaitController.WALK_ELBOW_EXTRA;

                simFwdVel = 3.2F;
                simVertVel = Mth.sin(phase * 2.0F) * 1.6F;
            }
            case DEMO_RUN -> {
                float phase = t * 9.0F;
                float stride = Mth.sin(phase);
                float cosStride = Mth.cos(phase);
                float liftL = Math.max(0.0F, cosStride);
                float liftR = Math.max(0.0F, -cosStride);
                target[CH_PELVIS_OFFSET] = -1.1F + Math.abs(cosStride) * 1.1F;
                target[CH_PELVIS_SHIFT_X] = stride * 0.45F;
                target[CH_TORSO_PITCH] = 13.5F + Math.abs(stride) * 2.5F;
                target[CH_TORSO_ROLL] = -stride * 4.0F;
                target[CH_HEAD_PITCH] = -6.0F;

                target[CH_L_LEG_UP_X] = stride * 46.0F + liftL * 16.0F;
                target[CH_L_LEG_LOW_X] = -liftL * 78.0F - Math.max(0.0F, -stride) * 18.0F;
                target[CH_R_LEG_UP_X] = -stride * 46.0F + liftR * 16.0F;
                target[CH_R_LEG_LOW_X] = -liftR * 78.0F - Math.max(0.0F, stride) * 18.0F;

                target[CH_L_FOOT_GROUND_W] = Mth.clamp(1.0F - liftL * 1.4F, 0.0F, 1.0F);
                target[CH_R_FOOT_GROUND_W] = Mth.clamp(1.0F - liftR * 1.4F, 0.0F, 1.0F);
                target[CH_L_FOOT_SWING_PITCH] = liftL * 18.0F;
                target[CH_R_FOOT_SWING_PITCH] = liftR * 18.0F;

                target[CH_L_ARM_UP_X] = -stride * 44.0F;
                target[CH_L_ARM_UP_Z] = -8.0F;
                target[CH_L_ARM_LOW_X] = 52.0F + Math.max(0.0F, -stride) * 18.0F;
                target[CH_R_ARM_UP_X] = stride * 44.0F;
                target[CH_R_ARM_UP_Z] = 8.0F;
                target[CH_R_ARM_LOW_X] = 52.0F + Math.max(0.0F, stride) * 18.0F;

                simFwdVel = 9.5F;
                simVertVel = Mth.sin(phase * 2.0F) * 3.8F;
            }
            case DEMO_WAVE -> {
                float wave = Mth.sin(t * 7.2F);
                target[CH_PELVIS_OFFSET] = 0.0F;
                target[CH_TORSO_PITCH] = -2.0F;
                target[CH_TORSO_ROLL] = -4.0F + wave * 1.2F;
                target[CH_HEAD_REL_YAW] = 8.0F + Mth.sin(t * 1.8F) * 4.0F;
                target[CH_HEAD_PITCH] = -3.0F;

                target[CH_L_LEG_UP_Z] = -3.0F;
                target[CH_R_LEG_UP_Z] = 3.0F;
                target[CH_L_FOOT_GROUND_W] = 1.0F;
                target[CH_R_FOOT_GROUND_W] = 1.0F;

                // 左手自然轻摆，右手高举挥手致意
                target[CH_L_ARM_UP_X] = 6.0F;
                target[CH_L_ARM_UP_Z] = -9.0F;
                target[CH_L_ARM_LOW_X] = 18.0F;

                target[CH_R_ARM_UP_X] = 128.0F;
                target[CH_R_ARM_UP_Y] = -14.0F;
                target[CH_R_ARM_UP_Z] = 24.0F + wave * 15.0F;
                target[CH_R_ARM_LOW_X] = 28.0F + wave * 14.0F;

                simYawVel = wave * 28.0F;
            }
            case DEMO_SIT -> {
                float sway = Mth.sin(t * 2.2F);
                target[CH_PELVIS_OFFSET] = -6.8F + Mth.sin(t * 1.5F) * 0.12F;
                target[CH_TORSO_PITCH] = 4.0F;
                target[CH_HEAD_REL_YAW] = Mth.sin(t * 0.9F) * 10.0F;
                target[CH_HEAD_PITCH] = 4.0F;

                target[CH_L_LEG_UP_X] = 82.0F;
                target[CH_L_LEG_UP_Z] = -5.5F;
                target[CH_L_LEG_LOW_X] = -76.0F + sway * 7.0F;
                target[CH_R_LEG_UP_X] = 82.0F;
                target[CH_R_LEG_UP_Z] = 5.5F;
                target[CH_R_LEG_LOW_X] = -76.0F - sway * 7.0F;

                target[CH_L_ARM_UP_X] = 22.0F;
                target[CH_L_ARM_UP_Z] = -11.0F;
                target[CH_L_ARM_LOW_X] = 24.0F;
                target[CH_R_ARM_UP_X] = 22.0F;
                target[CH_R_ARM_UP_Z] = 11.0F;
                target[CH_R_ARM_LOW_X] = 24.0F;
            }
            case DEMO_SLEEP -> {
                float breath = Mth.sin(t * 1.4F);
                target[CH_PELVIS_OFFSET] = -6.2F + breath * 0.18F;
                target[CH_TORSO_PITCH] = 15.0F + breath * 1.6F;
                target[CH_TORSO_ROLL] = 5.0F;
                target[CH_HEAD_REL_YAW] = 12.0F;
                target[CH_HEAD_PITCH] = 18.0F + breath * 1.2F;

                target[CH_L_LEG_UP_X] = 74.0F;
                target[CH_L_LEG_UP_Z] = -8.0F;
                target[CH_L_LEG_LOW_X] = -88.0F;
                target[CH_R_LEG_UP_X] = 78.0F;
                target[CH_R_LEG_UP_Z] = 8.0F;
                target[CH_R_LEG_LOW_X] = -92.0F;

                target[CH_L_ARM_UP_X] = 36.0F;
                target[CH_L_ARM_UP_Z] = -14.0F;
                target[CH_L_ARM_LOW_X] = 48.0F;
                target[CH_R_ARM_UP_X] = 36.0F;
                target[CH_R_ARM_UP_Z] = 14.0F;
                target[CH_R_ARM_LOW_X] = 48.0F;
            }
            default -> {
                double cycles = timeSec * 20.0D / GiantessIdlePose.cycleTicks(SHOWCASE_MASS);
                GiantessIdlePose idle = GiantessIdlePose.sample(cycles, GiantessDummyEntity.DEFAULT_SCALE, 1.0F);
                target[CH_TORSO_PITCH] = idle.torsoPitch();
                target[CH_TORSO_ROLL] = idle.torsoRoll();
                target[CH_HEAD_REL_YAW] = Mth.sin(t * 0.56F) * 7.0F;
                target[CH_HEAD_PITCH] = 4.0F + Mth.sin(t * 0.43F + 0.8F) * 3.0F;

                target[CH_L_LEG_UP_Z] = -2.2F;
                target[CH_R_LEG_UP_Z] = 2.2F;
                target[CH_L_FOOT_GROUND_W] = 1.0F;
                target[CH_R_FOOT_GROUND_W] = 1.0F;

                float spread = BipedalGaitController.WALK_ARM_SPREAD + idle.armSpread();
                target[CH_L_ARM_UP_X] = target[CH_R_ARM_UP_X] = idle.armPitch();
                target[CH_L_ARM_UP_Z] = -spread;
                target[CH_R_ARM_UP_Z] = spread;
                target[CH_L_ARM_LOW_X] = target[CH_R_ARM_LOW_X] = BipedalGaitController.WALK_ELBOW_BEND + idle.elbowBend();

                simFwdVel = 0.4F + Mth.sin(t * 1.3F) * 0.35F;
            }
        }

        // 切换动作时平滑过渡，无生硬瞬跳
        float blend = 1.0F - (float) Math.exp(-12.0D * dt);
        for (int i = 0; i < CHANNEL_COUNT; i++) {
            this.smoothVal[i] = Mth.lerp(blend, this.smoothVal[i], target[i]);
            this.smoothVel[i] = 0.0F;
        }

        // 同步驱动发丝与裙摆/外套衣摆次级物理
        float idleBreeze = Mth.sin(t * 2.1F) * 1.4F;
        float hairBackTarget = Mth.clamp(simFwdVel * 2.6F + idleBreeze, -10.0F, 34.0F);
        float ponytailTarget = Mth.clamp(simFwdVel * 3.2F + simVertVel * 1.5F + idleBreeze * 1.3F, -14.0F, 42.0F);
        float sideRollTarget = Mth.clamp(simYawVel * 0.16F + Mth.sin(t * 1.8F) * 1.5F, -14.0F, 14.0F);
        float skirtPitchTarget = Mth.clamp(-simFwdVel * 1.8F - idleBreeze * 0.6F, -22.0F, 12.0F);
        float skirtRollTarget = Mth.clamp(simYawVel * 0.14F, -14.0F, 14.0F);

        this.backHairPitch.step(hairBackTarget, 90.0F, 12.0F, dt, 38.0F);
        this.ponytailPitch.step(ponytailTarget, 82.0F, 10.5F, dt, 46.0F);
        this.ponytailRoll.step(sideRollTarget, 76.0F, 10.0F, dt, 24.0F);
        this.ahogePitch.step(Mth.clamp(simFwdVel * 1.6F + Mth.sin(t * 2.6F) * 3.0F, -14.0F, 22.0F), 110.0F, 11.0F, dt, 26.0F);
        this.ahogeRoll.step(sideRollTarget * 1.2F, 105.0F, 10.5F, dt, 24.0F);
        this.sideHairRoll.step(sideRollTarget, 92.0F, 12.5F, dt, 18.0F);
        this.bangsPitch.step(Mth.clamp(-simFwdVel * 0.7F + Mth.sin(t * 1.7F) * 0.8F, -8.0F, 8.0F), 115.0F, 14.0F, dt, 10.0F);
        this.skirtPitch.step(skirtPitchTarget, 88.0F, 12.0F, dt, 24.0F);
        this.skirtRoll.step(skirtRollTarget, 88.0F, 12.0F, dt, 18.0F);
    }
}
