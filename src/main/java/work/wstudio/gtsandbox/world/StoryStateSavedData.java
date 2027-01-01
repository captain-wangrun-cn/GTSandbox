package work.wstudio.gtsandbox.world;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * 剧情状态持久化存储（绑定主世界 {@link Level#OVERWORLD}，跨维度共享）。
 * <p>
 * 负责维护当前存档是否处于「剧情锁定（Story Lock）」状态，供控制终端删除保护、
 * 剧情主角不死护盾与后续故事事件线统一查询。
 */
public class StoryStateSavedData extends SavedData {

    private static final String DATA_NAME = "gtsandbox_story_state";
    private static final String TAG_STORY_LOCKED = "StoryLocked";

    private boolean storyLocked;

    /**
     * 获取当前服务端主世界的剧情状态存档实例。
     */
    public static StoryStateSavedData get(ServerLevel level) {
        ServerLevel overworld = level.getServer().getLevel(Level.OVERWORLD);
        ServerLevel storageLevel = overworld != null ? overworld : level;
        return storageLevel.getDataStorage().computeIfAbsent(
                StoryStateSavedData::load,
                StoryStateSavedData::new,
                DATA_NAME
        );
    }

    /**
     * 快捷查询当前世界是否已开启剧情锁。
     */
    public static boolean isStoryLocked(ServerLevel level) {
        return get(level).isStoryLocked();
    }

    public static StoryStateSavedData load(CompoundTag tag) {
        StoryStateSavedData data = new StoryStateSavedData();
        data.storyLocked = tag.getBoolean(TAG_STORY_LOCKED);
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        tag.putBoolean(TAG_STORY_LOCKED, this.storyLocked);
        return tag;
    }

    public boolean isStoryLocked() {
        return this.storyLocked;
    }

    public void setStoryLocked(boolean locked) {
        if (this.storyLocked != locked) {
            this.storyLocked = locked;
            this.setDirty();
        }
    }
}
