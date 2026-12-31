package work.wstudio.gtsandbox.model;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.List;

/**
 * 巨大娘参数化 12~14 块 3D OBB 与 2-Bone IK 解剖比例参数（统一归一化到 32px = 2.0 格标准基准空间）：
 * <ul>
 *   <li>内置体素白模与秦弦精模使用 {@link #STANDARD}，与原有数值逐位一致；</li>
 *   <li>外置模型由客户端 {@code SkeletonBoneMapper} 在「四肢零旋转归正后的骨骼局部空间」精确测得：
 *       包括各关节枢轴、各段真实横截面半宽/半深、相对枢轴中心偏移，以及独立的脚掌/鞋子 OBB 参数，
 *       彻底消除 A-Pose 外展膨胀、鞋尖拉宽小腿与关节错位，实现 100% 像素级贴合模型轮廓！</li>
 * </ul>
 */
public record GiantessRigProportions(
        // 躯干与腰部枢轴
        float torsoPivotY,
        float torsoCenterY,
        float torsoCenterZ,
        float torsoHalfW,
        float torsoHalfH,
        float torsoHalfD,

        // 头部与颈部枢轴
        float neckY,
        float neckZ,
        float headCenterOffsetY,
        float headCenterOffsetZ,
        float headHalfW,
        float headHalfH,
        float headHalfD,

        // 双臂与肩台（含归正后的真实横截面半宽/半深与相对肩枢轴外偏）
        float shoulderX,
        float shoulderY,
        float shoulderZ,
        float armUpperLen,
        float armLowerLen,
        float armUpperHalfW,
        float armUpperHalfD,
        float armLowerHalfW,
        float armLowerHalfD,
        float armCenterOutX,
        float armElbowOutX,
        float armElbowOffsetZ,

        // 双腿与髋关节（纯大腿/纯小腿柱体，不含鞋尖污染）
        float hipX,
        float hipY,
        float hipZ,
        float legUpperLen,
        float legLowerLen,
        float legUpperHalfW,
        float legUpperHalfD,
        float legLowerHalfW,
        float legLowerHalfD,
        float legCenterOutX,
        float legLowerOffsetZ,
        float legKneeOutX,
        float legKneeOffsetZ,

        // 独立脚掌/鞋子 OBB（存在独立 Foot 骨骼且有前伸鞋尖时启用，不拉胖小腿！）
        boolean hasFootObb,
        float footHalfW,
        float footHalfH,
        float footHalfD,
        float footOffsetZ,

        // 踝关节相对膝关节的局部枢轴偏移（32px 标准空间，供外置烘焙脚掌/靴子 OBB 精确同步踝关节水平贴地补偿）
        float ankleOffsetOutX,
        float ankleOffsetY,
        float ankleOffsetZ,

        // 仿 UE Physics Asset：由原模型 GeoCube 自动聚类烘焙的逐骨局部 OBB 集（空列表时回退为 14 块参数化 OBB）
        List<BakedBoneObb> bakedObbs
) {
    /** GTSandbox 原生 32px 白模 / 秦弦默认解剖比例（与原有硬编码数值完全等价） */
    public static final GiantessRigProportions STANDARD = new GiantessRigProportions(
            12.0F, 18.0F, 0.0F, 4.0F, 6.0F, 2.35F,
            24.0F, 0.0F, 4.0F, 0.0F, 4.0F, 4.0F, 4.0F,
            5.5F, 23.0F, 0.0F, 5.0F, 6.0F, 1.75F, 1.75F, 1.75F, 1.75F, 0.0F, 0.0F, 0.0F,
            2.0F, 12.0F, 0.0F, 6.0F, 6.0F, 2.05F, 2.05F, 2.05F, 2.20F, 0.0F, 0.0F, 0.0F, 0.0F,
            false, 2.0F, 1.5F, 2.5F, -0.5F,
            0.0F, -6.0F, 0.0F,
            List.of()
    );

    public boolean hasBakedObbs() {
        return this.bakedObbs != null && !this.bakedObbs.isEmpty();
    }

    public GiantessRigProportions withBakedObbs(List<BakedBoneObb> obbs) {
        return new GiantessRigProportions(
                this.torsoPivotY, this.torsoCenterY, this.torsoCenterZ, this.torsoHalfW, this.torsoHalfH, this.torsoHalfD,
                this.neckY, this.neckZ, this.headCenterOffsetY, this.headCenterOffsetZ, this.headHalfW, this.headHalfH, this.headHalfD,
                this.shoulderX, this.shoulderY, this.shoulderZ, this.armUpperLen, this.armLowerLen,
                this.armUpperHalfW, this.armUpperHalfD, this.armLowerHalfW, this.armLowerHalfD,
                this.armCenterOutX, this.armElbowOutX, this.armElbowOffsetZ,
                this.hipX, this.hipY, this.hipZ, this.legUpperLen, this.legLowerLen,
                this.legUpperHalfW, this.legUpperHalfD, this.legLowerHalfW, this.legLowerHalfD,
                this.legCenterOutX, this.legLowerOffsetZ, this.legKneeOutX, this.legKneeOffsetZ,
                this.hasFootObb, this.footHalfW, this.footHalfH, this.footHalfD, this.footOffsetZ,
                this.ankleOffsetOutX, this.ankleOffsetY, this.ankleOffsetZ,
                obbs != null ? List.copyOf(obbs) : List.of()
        ).clamped();
    }

    /**
     * 安全区间校验与钳制，防止异常外部包或恶意网络包构造出极端畸形/零体积/超大 OBB。
     */
    public GiantessRigProportions clamped() {
        return new GiantessRigProportions(
                Mth.clamp(this.torsoPivotY, 4.0F, 24.0F),
                Mth.clamp(this.torsoCenterY, 8.0F, 28.0F),
                Mth.clamp(this.torsoCenterZ, -4.0F, 4.0F),
                Mth.clamp(this.torsoHalfW, 1.3F, 7.5F),
                Mth.clamp(this.torsoHalfH, 2.5F, 10.0F),
                Mth.clamp(this.torsoHalfD, 0.9F, 5.5F),

                Mth.clamp(this.neckY, 16.0F, 30.0F),
                Mth.clamp(this.neckZ, -4.0F, 4.0F),
                Mth.clamp(this.headCenterOffsetY, 1.5F, 7.5F),
                Mth.clamp(this.headCenterOffsetZ, -3.0F, 3.0F),
                Mth.clamp(this.headHalfW, 1.8F, 7.0F),
                Mth.clamp(this.headHalfH, 1.8F, 7.0F),
                Mth.clamp(this.headHalfD, 1.8F, 7.0F),

                Mth.clamp(this.shoulderX, 1.8F, 8.5F),
                Mth.clamp(this.shoulderY, 15.0F, 29.0F),
                Mth.clamp(this.shoulderZ, -4.0F, 4.0F),
                Mth.clamp(this.armUpperLen, 2.0F, 11.0F),
                Mth.clamp(this.armLowerLen, 2.0F, 12.0F),
                Mth.clamp(this.armUpperHalfW, 0.65F, 3.0F),
                Mth.clamp(this.armUpperHalfD, 0.65F, 3.0F),
                Mth.clamp(this.armLowerHalfW, 0.60F, 3.0F),
                Mth.clamp(this.armLowerHalfD, 0.60F, 3.0F),
                Mth.clamp(this.armCenterOutX, -2.0F, 2.5F),
                Mth.clamp(this.armElbowOutX, -3.5F, 3.5F),
                Mth.clamp(this.armElbowOffsetZ, -3.5F, 3.5F),

                Mth.clamp(this.hipX, 0.9F, 5.0F),
                Mth.clamp(this.hipY, 5.0F, 22.0F),
                Mth.clamp(this.hipZ, -4.0F, 4.0F),
                Mth.clamp(this.legUpperLen, 2.2F, 12.5F),
                Mth.clamp(this.legLowerLen, 2.2F, 12.5F),
                Mth.clamp(this.legUpperHalfW, 0.80F, 3.8F),
                Mth.clamp(this.legUpperHalfD, 0.80F, 3.8F),
                Mth.clamp(this.legLowerHalfW, 0.75F, 3.8F),
                Mth.clamp(this.legLowerHalfD, 0.75F, 3.8F),
                Mth.clamp(this.legCenterOutX, -2.0F, 2.0F),
                Mth.clamp(this.legLowerOffsetZ, -2.5F, 2.5F),
                Mth.clamp(this.legKneeOutX, -3.5F, 3.5F),
                Mth.clamp(this.legKneeOffsetZ, -3.5F, 3.5F),

                this.hasFootObb,
                Mth.clamp(this.footHalfW, 0.80F, 3.8F),
                Mth.clamp(this.footHalfH, 0.60F, 3.5F),
                Mth.clamp(this.footHalfD, 1.00F, 4.5F),
                Mth.clamp(this.footOffsetZ, -3.5F, 2.0F),

                Mth.clamp(this.ankleOffsetOutX, -3.5F, 3.5F),
                Mth.clamp(this.ankleOffsetY, -14.0F, -0.5F),
                Mth.clamp(this.ankleOffsetZ, -3.5F, 3.5F),

                clampBakedList(this.bakedObbs)
        );
    }

    private static List<BakedBoneObb> clampBakedList(List<BakedBoneObb> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        int count = Math.min(raw.size(), BakedBoneObb.MAX_BAKED_OBBS);
        List<BakedBoneObb> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            BakedBoneObb b = raw.get(i);
            if (b != null) {
                out.add(b.clamped());
            }
        }
        return List.copyOf(out);
    }

    public double totalLegLen() {
        return (double) this.legUpperLen + (double) this.legLowerLen;
    }

    public double totalArmLen() {
        return (double) this.armUpperLen + (double) this.armLowerLen;
    }

    /**
     * 判断两组比例在数值上是否基本一致（用于客户端防抖判断是否需要补发同步包）。
     */
    public boolean approxEquals(GiantessRigProportions other) {
        if (other == null) {
            return false;
        }
        return this.hasFootObb == other.hasFootObb
                && diff(this.torsoPivotY, other.torsoPivotY)
                && diff(this.torsoCenterY, other.torsoCenterY)
                && diff(this.torsoHalfW, other.torsoHalfW)
                && diff(this.torsoHalfH, other.torsoHalfH)
                && diff(this.torsoHalfD, other.torsoHalfD)
                && diff(this.neckY, other.neckY)
                && diff(this.headHalfW, other.headHalfW)
                && diff(this.headHalfH, other.headHalfH)
                && diff(this.shoulderX, other.shoulderX)
                && diff(this.shoulderY, other.shoulderY)
                && diff(this.armUpperLen, other.armUpperLen)
                && diff(this.armLowerLen, other.armLowerLen)
                && diff(this.armUpperHalfW, other.armUpperHalfW)
                && diff(this.armCenterOutX, other.armCenterOutX)
                && diff(this.armElbowOutX, other.armElbowOutX)
                && diff(this.armElbowOffsetZ, other.armElbowOffsetZ)
                && diff(this.hipX, other.hipX)
                && diff(this.hipY, other.hipY)
                && diff(this.legUpperLen, other.legUpperLen)
                && diff(this.legLowerLen, other.legLowerLen)
                && diff(this.legUpperHalfW, other.legUpperHalfW)
                && diff(this.legLowerHalfW, other.legLowerHalfW)
                && diff(this.legLowerHalfD, other.legLowerHalfD)
                && diff(this.legCenterOutX, other.legCenterOutX)
                && diff(this.legKneeOutX, other.legKneeOutX)
                && diff(this.legKneeOffsetZ, other.legKneeOffsetZ)
                && diff(this.footHalfD, other.footHalfD)
                && diff(this.footOffsetZ, other.footOffsetZ)
                && diff(this.ankleOffsetOutX, other.ankleOffsetOutX)
                && diff(this.ankleOffsetY, other.ankleOffsetY)
                && diff(this.ankleOffsetZ, other.ankleOffsetZ)
                && bakedListApproxEquals(this.bakedObbs, other.bakedObbs);
    }

    private static boolean bakedListApproxEquals(List<BakedBoneObb> a, List<BakedBoneObb> b) {
        int sa = a != null ? a.size() : 0;
        int sb = b != null ? b.size() : 0;
        if (sa != sb) {
            return false;
        }
        for (int i = 0; i < sa; i++) {
            if (!a.get(i).approxEquals(b.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean diff(float a, float b) {
        return Math.abs(a - b) <= 0.03F;
    }

    // ==================== NBT 读写（支持实体数据同步与存档持久化） ====================

    public CompoundTag toNbt() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("v", 5);
        tag.putFloat("tpY", this.torsoPivotY);
        tag.putFloat("tcY", this.torsoCenterY);
        tag.putFloat("tcZ", this.torsoCenterZ);
        tag.putFloat("tHW", this.torsoHalfW);
        tag.putFloat("tHH", this.torsoHalfH);
        tag.putFloat("tHD", this.torsoHalfD);

        tag.putFloat("nY", this.neckY);
        tag.putFloat("nZ", this.neckZ);
        tag.putFloat("hOY", this.headCenterOffsetY);
        tag.putFloat("hOZ", this.headCenterOffsetZ);
        tag.putFloat("hHW", this.headHalfW);
        tag.putFloat("hHH", this.headHalfH);
        tag.putFloat("hHD", this.headHalfD);

        tag.putFloat("sX", this.shoulderX);
        tag.putFloat("sY", this.shoulderY);
        tag.putFloat("sZ", this.shoulderZ);
        tag.putFloat("aUL", this.armUpperLen);
        tag.putFloat("aLL", this.armLowerLen);
        tag.putFloat("aUW", this.armUpperHalfW);
        tag.putFloat("aUD", this.armUpperHalfD);
        tag.putFloat("aLW", this.armLowerHalfW);
        tag.putFloat("aLD", this.armLowerHalfD);
        tag.putFloat("aOX", this.armCenterOutX);
        tag.putFloat("aEOX", this.armElbowOutX);
        tag.putFloat("aEOZ", this.armElbowOffsetZ);

        tag.putFloat("hpX", this.hipX);
        tag.putFloat("hpY", this.hipY);
        tag.putFloat("hpZ", this.hipZ);
        tag.putFloat("lUL", this.legUpperLen);
        tag.putFloat("lLL", this.legLowerLen);
        tag.putFloat("lUW", this.legUpperHalfW);
        tag.putFloat("lUD", this.legUpperHalfD);
        tag.putFloat("lLW", this.legLowerHalfW);
        tag.putFloat("lLD", this.legLowerHalfD);
        tag.putFloat("lOX", this.legCenterOutX);
        tag.putFloat("lLZ", this.legLowerOffsetZ);
        tag.putFloat("lKOX", this.legKneeOutX);
        tag.putFloat("lKOZ", this.legKneeOffsetZ);

        tag.putBoolean("hasFt", this.hasFootObb);
        tag.putFloat("fHW", this.footHalfW);
        tag.putFloat("fHH", this.footHalfH);
        tag.putFloat("fHD", this.footHalfD);
        tag.putFloat("fOZ", this.footOffsetZ);
        tag.putFloat("akOX", this.ankleOffsetOutX);
        tag.putFloat("akOY", this.ankleOffsetY);
        tag.putFloat("akOZ", this.ankleOffsetZ);
        if (this.bakedObbs != null && !this.bakedObbs.isEmpty()) {
            ListTag list = new ListTag();
            for (BakedBoneObb obb : this.bakedObbs) {
                list.add(obb.toNbt());
            }
            tag.put("baked", list);
        }
        return tag;
    }

    public static GiantessRigProportions fromNbt(CompoundTag tag) {
        if (tag == null || tag.isEmpty() || !tag.contains("hpY")) {
            return STANDARD;
        }
        return new GiantessRigProportions(
                getF(tag, "tpY", STANDARD.torsoPivotY),
                getF(tag, "tcY", STANDARD.torsoCenterY),
                getF(tag, "tcZ", STANDARD.torsoCenterZ),
                getF(tag, "tHW", STANDARD.torsoHalfW),
                getF(tag, "tHH", STANDARD.torsoHalfH),
                getF(tag, "tHD", STANDARD.torsoHalfD),

                getF(tag, "nY", STANDARD.neckY),
                getF(tag, "nZ", STANDARD.neckZ),
                getF(tag, "hOY", STANDARD.headCenterOffsetY),
                getF(tag, "hOZ", STANDARD.headCenterOffsetZ),
                getF(tag, "hHW", STANDARD.headHalfW),
                getF(tag, "hHH", STANDARD.headHalfH),
                getF(tag, "hHD", STANDARD.headHalfD),

                getF(tag, "sX", STANDARD.shoulderX),
                getF(tag, "sY", STANDARD.shoulderY),
                getF(tag, "sZ", STANDARD.shoulderZ),
                getF(tag, "aUL", STANDARD.armUpperLen),
                getF(tag, "aLL", STANDARD.armLowerLen),
                getF(tag, "aUW", STANDARD.armUpperHalfW),
                getF(tag, "aUD", getF(tag, "aUW", STANDARD.armUpperHalfD)),
                getF(tag, "aLW", STANDARD.armLowerHalfW),
                getF(tag, "aLD", getF(tag, "aLW", STANDARD.armLowerHalfD)),
                getF(tag, "aOX", 0.0F),
                getF(tag, "aEOX", 0.0F),
                getF(tag, "aEOZ", 0.0F),

                getF(tag, "hpX", STANDARD.hipX),
                getF(tag, "hpY", STANDARD.hipY),
                getF(tag, "hpZ", STANDARD.hipZ),
                getF(tag, "lUL", STANDARD.legUpperLen),
                getF(tag, "lLL", STANDARD.legLowerLen),
                getF(tag, "lUW", STANDARD.legUpperHalfW),
                getF(tag, "lUD", getF(tag, "lUW", STANDARD.legUpperHalfD)),
                getF(tag, "lLW", STANDARD.legLowerHalfW),
                getF(tag, "lLD", STANDARD.legLowerHalfD),
                getF(tag, "lOX", 0.0F),
                getF(tag, "lLZ", 0.0F),
                getF(tag, "lKOX", 0.0F),
                getF(tag, "lKOZ", 0.0F),

                tag.getBoolean("hasFt"),
                getF(tag, "fHW", STANDARD.footHalfW),
                getF(tag, "fHH", STANDARD.footHalfH),
                getF(tag, "fHD", STANDARD.footHalfD),
                getF(tag, "fOZ", STANDARD.footOffsetZ),

                getF(tag, "akOX", 0.0F),
                getF(tag, "akOY", -getF(tag, "lLL", STANDARD.legLowerLen)),
                getF(tag, "akOZ", 0.0F),

                readBakedListNbt(tag)
        ).clamped();
    }

    private static List<BakedBoneObb> readBakedListNbt(CompoundTag tag) {
        if (!tag.contains("baked", Tag.TAG_LIST)) {
            return List.of();
        }
        ListTag list = tag.getList("baked", Tag.TAG_COMPOUND);
        int count = Math.min(list.size(), BakedBoneObb.MAX_BAKED_OBBS);
        List<BakedBoneObb> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            out.add(BakedBoneObb.fromNbt(list.getCompound(i)));
        }
        return List.copyOf(out);
    }

    private static float getF(CompoundTag tag, String key, float fallback) {
        return tag.contains(key) ? tag.getFloat(key) : fallback;
    }

    // ==================== 网络紧凑序列化 ====================

    public void write(FriendlyByteBuf buf) {
        buf.writeFloat(this.torsoPivotY);
        buf.writeFloat(this.torsoCenterY);
        buf.writeFloat(this.torsoCenterZ);
        buf.writeFloat(this.torsoHalfW);
        buf.writeFloat(this.torsoHalfH);
        buf.writeFloat(this.torsoHalfD);

        buf.writeFloat(this.neckY);
        buf.writeFloat(this.neckZ);
        buf.writeFloat(this.headCenterOffsetY);
        buf.writeFloat(this.headCenterOffsetZ);
        buf.writeFloat(this.headHalfW);
        buf.writeFloat(this.headHalfH);
        buf.writeFloat(this.headHalfD);

        buf.writeFloat(this.shoulderX);
        buf.writeFloat(this.shoulderY);
        buf.writeFloat(this.shoulderZ);
        buf.writeFloat(this.armUpperLen);
        buf.writeFloat(this.armLowerLen);
        buf.writeFloat(this.armUpperHalfW);
        buf.writeFloat(this.armUpperHalfD);
        buf.writeFloat(this.armLowerHalfW);
        buf.writeFloat(this.armLowerHalfD);
        buf.writeFloat(this.armCenterOutX);
        buf.writeFloat(this.armElbowOutX);
        buf.writeFloat(this.armElbowOffsetZ);

        buf.writeFloat(this.hipX);
        buf.writeFloat(this.hipY);
        buf.writeFloat(this.hipZ);
        buf.writeFloat(this.legUpperLen);
        buf.writeFloat(this.legLowerLen);
        buf.writeFloat(this.legUpperHalfW);
        buf.writeFloat(this.legUpperHalfD);
        buf.writeFloat(this.legLowerHalfW);
        buf.writeFloat(this.legLowerHalfD);
        buf.writeFloat(this.legCenterOutX);
        buf.writeFloat(this.legLowerOffsetZ);
        buf.writeFloat(this.legKneeOutX);
        buf.writeFloat(this.legKneeOffsetZ);

        buf.writeBoolean(this.hasFootObb);
        buf.writeFloat(this.footHalfW);
        buf.writeFloat(this.footHalfH);
        buf.writeFloat(this.footHalfD);
        buf.writeFloat(this.footOffsetZ);
        buf.writeFloat(this.ankleOffsetOutX);
        buf.writeFloat(this.ankleOffsetY);
        buf.writeFloat(this.ankleOffsetZ);

        int bakedCount = this.bakedObbs != null ? Math.min(this.bakedObbs.size(), BakedBoneObb.MAX_BAKED_OBBS) : 0;
        buf.writeVarInt(bakedCount);
        for (int i = 0; i < bakedCount; i++) {
            this.bakedObbs.get(i).write(buf);
        }
    }

    public static GiantessRigProportions read(FriendlyByteBuf buf) {
        float tpY = buf.readFloat(), tcY = buf.readFloat(), tcZ = buf.readFloat();
        float tHW = buf.readFloat(), tHH = buf.readFloat(), tHD = buf.readFloat();

        float nY = buf.readFloat(), nZ = buf.readFloat(), hOY = buf.readFloat(), hOZ = buf.readFloat();
        float hHW = buf.readFloat(), hHH = buf.readFloat(), hHD = buf.readFloat();

        float sX = buf.readFloat(), sY = buf.readFloat(), sZ = buf.readFloat();
        float aUL = buf.readFloat(), aLL = buf.readFloat();
        float aUW = buf.readFloat(), aUD = buf.readFloat(), aLW = buf.readFloat(), aLD = buf.readFloat();
        float aOX = buf.readFloat(), aEOX = buf.readFloat(), aEOZ = buf.readFloat();

        float hpX = buf.readFloat(), hpY = buf.readFloat(), hpZ = buf.readFloat();
        float lUL = buf.readFloat(), lLL = buf.readFloat();
        float lUW = buf.readFloat(), lUD = buf.readFloat(), lLW = buf.readFloat(), lLD = buf.readFloat();
        float lOX = buf.readFloat(), lLZ = buf.readFloat(), lKOX = buf.readFloat(), lKOZ = buf.readFloat();

        boolean hasFt = buf.readBoolean();
        float fHW = buf.readFloat(), fHH = buf.readFloat(), fHD = buf.readFloat(), fOZ = buf.readFloat();
        float akOX = buf.readFloat(), akOY = buf.readFloat(), akOZ = buf.readFloat();

        int bakedCount = Mth.clamp(buf.readVarInt(), 0, BakedBoneObb.MAX_BAKED_OBBS);
        List<BakedBoneObb> baked = bakedCount > 0 ? new ArrayList<>(bakedCount) : List.of();
        for (int i = 0; i < bakedCount; i++) {
            baked.add(BakedBoneObb.read(buf));
        }

        return new GiantessRigProportions(
                tpY, tcY, tcZ, tHW, tHH, tHD,
                nY, nZ, hOY, hOZ, hHW, hHH, hHD,
                sX, sY, sZ, aUL, aLL, aUW, aUD, aLW, aLD, aOX, aEOX, aEOZ,
                hpX, hpY, hpZ, lUL, lLL, lUW, lUD, lLW, lLD, lOX, lLZ, lKOX, lKOZ,
                hasFt, fHW, fHH, fHD, fOZ,
                akOX, akOY, akOZ,
                baked
        ).clamped();
    }
}
