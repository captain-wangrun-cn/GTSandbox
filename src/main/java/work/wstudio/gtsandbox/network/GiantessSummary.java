package work.wstudio.gtsandbox.network;

import net.minecraft.network.FriendlyByteBuf;

import java.util.UUID;

/**
 * 服务端同步给控制终端 GUI 的单个巨大娘实体快照。
 */
public record GiantessSummary(
        UUID uuid,
        String label,
        float scale,
        float soundScale,
        String modelPreset,
        int paceMode,
        int posture,
        boolean rushing,
        double x,
        double y,
        double z,
        double distance,
        boolean following,
        boolean hasGoto,
        int grabState,
        int climbState,
        int directedAttackMode,
        boolean hasOwner,
        boolean ownedByMe,
        boolean loaded,
        boolean storyProtagonist,
        boolean storyDeleteProtected,
        boolean incapacitated
) {
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(this.uuid);
        buf.writeUtf(this.label, 64);
        buf.writeFloat(this.scale);
        buf.writeFloat(this.soundScale);
        buf.writeUtf(this.modelPreset, 128);
        buf.writeVarInt(this.paceMode);
        buf.writeVarInt(this.posture);
        buf.writeBoolean(this.rushing);
        buf.writeDouble(this.x);
        buf.writeDouble(this.y);
        buf.writeDouble(this.z);
        buf.writeDouble(this.distance);
        buf.writeBoolean(this.following);
        buf.writeBoolean(this.hasGoto);
        buf.writeVarInt(this.grabState);
        buf.writeVarInt(this.climbState);
        buf.writeVarInt(this.directedAttackMode);
        buf.writeBoolean(this.hasOwner);
        buf.writeBoolean(this.ownedByMe);
        buf.writeBoolean(this.loaded);
        buf.writeBoolean(this.storyProtagonist);
        buf.writeBoolean(this.storyDeleteProtected);
        buf.writeBoolean(this.incapacitated);
    }

    public static GiantessSummary read(FriendlyByteBuf buf) {
        return new GiantessSummary(
                buf.readUUID(),
                buf.readUtf(64),
                buf.readFloat(),
                buf.readFloat(),
                buf.readUtf(128),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readBoolean(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean()
        );
    }

    public String getStatusText() {
        if (!this.loaded) {
            return "未加载";
        }
        if (this.incapacitated) {
            return "倒地休眠";
        }
        if (this.directedAttackMode != work.wstudio.gtsandbox.entity.GiantessDirectedAttackController.MODE_NONE) {
            return work.wstudio.gtsandbox.entity.GiantessDirectedAttackController.getModeDisplayName(this.directedAttackMode);
        }
        if (this.climbState != 0) {
            return "攀爬中";
        }
        if (this.grabState != 0) {
            return "互动抓取";
        }
        if (this.posture != 0) {
            return work.wstudio.gtsandbox.entity.GiantessDummyEntity.getPostureDisplayName(this.posture);
        }
        if (this.rushing && this.hasGoto) {
            return "大步奔袭";
        }
        if (this.hasGoto) {
            return "前往中";
        }
        if (this.following) {
            return "跟随中";
        }
        return "待机";
    }

    /** 返回当前实体状态摘要的本地化键（双端安全）。 */
    public String getStatusTranslationKey() {
        if (!this.loaded) {
            return "gtsandbox.status.unloaded";
        }
        if (this.incapacitated) {
            return "gtsandbox.status.incapacitated";
        }
        if (this.directedAttackMode != work.wstudio.gtsandbox.entity.GiantessDirectedAttackController.MODE_NONE) {
            return work.wstudio.gtsandbox.entity.GiantessDirectedAttackController
                    .getModeTranslationKey(this.directedAttackMode);
        }
        if (this.climbState != 0) {
            return "gtsandbox.status.climbing";
        }
        if (this.grabState != 0) {
            return "gtsandbox.status.grabbing";
        }
        if (this.posture != 0) {
            return work.wstudio.gtsandbox.entity.GiantessPostureController.getTranslationKey(this.posture);
        }
        if (this.rushing && this.hasGoto) {
            return "gtsandbox.status.rushing";
        }
        if (this.hasGoto) {
            return "gtsandbox.status.going";
        }
        if (this.following) {
            return "gtsandbox.status.following";
        }
        return "gtsandbox.status.idle";
    }
}
