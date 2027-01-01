package work.wstudio.gtsandbox.world;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.Nullable;

import work.wstudio.gtsandbox.entity.GiantessDummyEntity;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 按维度持久化的巨大娘轻量花名册（不强制常驻加载区块，零额外 TPS 负担）。
 * <p>
 * 解决玩家离开模拟距离导致区块卸载后，控制终端误报“当前维度暂无巨人”、无法远程传送或
 * 地平线远景剪影中断的问题。实体死亡、被 {@code discard} 或切换维度时立即移除；
 * 仅区块卸载时保留最新坐标与外观快照。
 */
public class GiantessRegistrySavedData extends SavedData {

    private static final String DATA_NAME = "gtsandbox_giantess_registry";
    private static final String TAG_ENTRIES = "Entries";
    private static final double MIN_POS_CHANGE_SQ = 0.0625D;        // 0.25 格以上位移才标记写盘

    /** 单个已登记巨大娘的持久化轻量快照。 */
    public record Entry(
            UUID uuid,
            @Nullable String customName,
            double x,
            double y,
            double z,
            float bodyYawDeg,
            float scale,
            float soundScale,
            String modelPreset,
            int paceMode,
            int posture,
            boolean following,
            boolean hasGoto,
            boolean rushing,
            @Nullable UUID ownerUuid,
            boolean storyProtagonist
    ) {
        public String resolveDisplayName(int fallbackIndex) {
            if (this.customName != null && !this.customName.isBlank()) {
                return this.customName;
            }
            return "巨人 #" + fallbackIndex;
        }

        public boolean isOwner(@Nullable UUID playerUuid) {
            return this.ownerUuid != null && this.ownerUuid.equals(playerUuid);
        }

        private boolean isCloseTo(Entry other) {
            double dx = this.x - other.x;
            double dy = this.y - other.y;
            double dz = this.z - other.z;
            return (dx * dx + dy * dy + dz * dz) < MIN_POS_CHANGE_SQ
                    && Math.abs(this.bodyYawDeg - other.bodyYawDeg) < 1.0F
                    && Math.abs(this.scale - other.scale) < 0.01F
                    && Math.abs(this.soundScale - other.soundScale) < 0.01F
                    && this.paceMode == other.paceMode
                    && this.posture == other.posture
                    && this.following == other.following
                    && this.hasGoto == other.hasGoto
                    && this.rushing == other.rushing
                    && java.util.Objects.equals(this.customName, other.customName)
                    && java.util.Objects.equals(this.modelPreset, other.modelPreset)
                    && java.util.Objects.equals(this.ownerUuid, other.ownerUuid)
                    && this.storyProtagonist == other.storyProtagonist;
        }

        private CompoundTag toNbt() {
            CompoundTag tag = new CompoundTag();
            tag.putUUID("UUID", this.uuid);
            if (this.customName != null && !this.customName.isBlank()) {
                tag.putString("CustomName", this.customName);
            }
            tag.putDouble("X", this.x);
            tag.putDouble("Y", this.y);
            tag.putDouble("Z", this.z);
            tag.putFloat("Yaw", this.bodyYawDeg);
            tag.putFloat("Scale", this.scale);
            tag.putFloat("SoundScale", this.soundScale);
            tag.putString("Model", this.modelPreset != null ? this.modelPreset : GiantessDummyEntity.DEFAULT_MODEL_PRESET);
            tag.putInt("Pace", this.paceMode);
            tag.putInt("Posture", this.posture);
            tag.putBoolean("Following", this.following);
            tag.putBoolean("HasGoto", this.hasGoto);
            tag.putBoolean("Rushing", this.rushing);
            if (this.ownerUuid != null) {
                tag.putUUID("OwnerUUID", this.ownerUuid);
            }
            tag.putBoolean("StoryProtagonist", this.storyProtagonist);
            return tag;
        }

        @Nullable
        private static Entry fromNbt(CompoundTag tag) {
            if (!tag.hasUUID("UUID")) {
                return null;
            }
            UUID uuid = tag.getUUID("UUID");
            String name = tag.contains("CustomName", Tag.TAG_STRING) ? tag.getString("CustomName") : null;
            String model = tag.contains("Model", Tag.TAG_STRING)
                    ? tag.getString("Model")
                    : GiantessDummyEntity.DEFAULT_MODEL_PRESET;
            UUID owner = tag.hasUUID("OwnerUUID") ? tag.getUUID("OwnerUUID") : null;
            return new Entry(
                    uuid,
                    name,
                    tag.getDouble("X"),
                    tag.getDouble("Y"),
                    tag.getDouble("Z"),
                    tag.getFloat("Yaw"),
                    Math.max(GiantessDummyEntity.MIN_SCALE, tag.getFloat("Scale")),
                    tag.getFloat("SoundScale"),
                    model,
                    tag.getInt("Pace"),
                    tag.getInt("Posture"),
                    tag.getBoolean("Following"),
                    tag.getBoolean("HasGoto"),
                    tag.getBoolean("Rushing"),
                    owner,
                    tag.getBoolean("StoryProtagonist")
            );
        }
    }

    private final Map<UUID, Entry> entries = new LinkedHashMap<>();

    public static GiantessRegistrySavedData get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(
                GiantessRegistrySavedData::load,
                GiantessRegistrySavedData::new,
                DATA_NAME
        );
    }

    public static GiantessRegistrySavedData load(CompoundTag tag) {
        GiantessRegistrySavedData data = new GiantessRegistrySavedData();
        if (tag.contains(TAG_ENTRIES, Tag.TAG_LIST)) {
            ListTag list = tag.getList(TAG_ENTRIES, Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                Entry entry = Entry.fromNbt(list.getCompound(i));
                if (entry != null) {
                    data.entries.put(entry.uuid(), entry);
                }
            }
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        ListTag list = new ListTag();
        for (Entry entry : this.entries.values()) {
            list.add(entry.toNbt());
        }
        tag.put(TAG_ENTRIES, list);
        return tag;
    }

    /**
     * 服务端便捷登记/刷新：在客户端调用直接忽略。
     */
    public static void recordIfServer(GiantessDummyEntity entity) {
        if (entity.level() instanceof ServerLevel serverLevel && entity.isAlive()) {
            get(serverLevel).record(entity);
        }
    }

    /**
     * 服务端便捷移除（死亡、被删除或离开当前维度时调用）。
     */
    public static void removeIfServer(GiantessDummyEntity entity) {
        if (entity.level() instanceof ServerLevel serverLevel) {
            get(serverLevel).remove(entity.getUUID());
        }
    }

    public void record(GiantessDummyEntity entity) {
        String customName = entity.hasCustomName() && entity.getCustomName() != null
                ? entity.getCustomName().getString()
                : null;
        Entry next = new Entry(
                entity.getUUID(),
                customName,
                entity.getX(),
                entity.getY(),
                entity.getZ(),
                entity.yBodyRot,
                entity.getGiantessScale(),
                entity.getFootstepSoundScale(),
                entity.getModelPreset(),
                entity.getPaceMode(),
                entity.getPosture(),
                entity.isFollowingPlayer(),
                entity.hasGotoTarget(),
                entity.isOneShotRushActive(),
                entity.getOwnerUuid(),
                entity.isStoryProtagonist()
        );
        Entry prev = this.entries.get(next.uuid());
        if (prev != null && prev.isCloseTo(next)) {
            return;
        }
        this.entries.put(next.uuid(), next);
        this.setDirty();
    }

    public boolean remove(UUID uuid) {
        if (this.entries.remove(uuid) != null) {
            this.setDirty();
            return true;
        }
        return false;
    }

    @Nullable
    public Entry getEntry(@Nullable UUID uuid) {
        return uuid == null ? null : this.entries.get(uuid);
    }

    public Collection<Entry> getEntries() {
        return Collections.unmodifiableCollection(this.entries.values());
    }

    /**
     * 仅在创造终端远程“GTS传送到面前”时临时加载记录所在的源区块并取回实体，
     * 避免常规运行常驻加载大量区块；若源区块内已无该实体，则返回 {@code null}。
     */
    @Nullable
    public static GiantessDummyEntity forceLoadAndResolve(ServerLevel level, Entry entry) {
        Entity direct = level.getEntity(entry.uuid());
        if (direct instanceof GiantessDummyEntity giantess && giantess.isAlive()) {
            return giantess;
        }
        int chunkX = (int) Math.floor(entry.x()) >> 4;
        int chunkZ = (int) Math.floor(entry.z()) >> 4;
        level.getChunk(chunkX, chunkZ);
        Entity afterLoad = level.getEntity(entry.uuid());
        if (afterLoad instanceof GiantessDummyEntity giantess && giantess.isAlive()) {
            return giantess;
        }
        return null;
    }
}
