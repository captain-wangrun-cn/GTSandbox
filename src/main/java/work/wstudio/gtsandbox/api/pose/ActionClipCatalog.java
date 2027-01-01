package work.wstudio.gtsandbox.api.pose;

import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 动作包与静态姿态全局注册表（双端安全，对齐 {@code GiantessModelCatalog}）。
 * 统一管理 {@code builtin:}、{@code local:} 与 {@code ext:} 命名空间动作片段。
 */
public final class ActionClipCatalog {

    private static final Map<String, ActionClip> CLIPS = new LinkedHashMap<>();

    private ActionClipCatalog() {
    }

    /** 注册或覆盖一个动作片段。 */
    public static synchronized void register(ActionClip clip) {
        if (clip == null) {
            return;
        }
        CLIPS.put(clip.id(), clip);
    }

    /** 按 ID 查询动作片段。 */
    @Nullable
    public static synchronized ActionClip get(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        return CLIPS.get(ActionClip.normalizeId(id));
    }

    /** 移除指定 ID 的动作片段（常用于本地列表刷新）。 */
    public static synchronized void remove(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return;
        }
        CLIPS.remove(ActionClip.normalizeId(id));
    }

    /** 返回当前已注册的所有动作片段快照。 */
    public static synchronized Collection<ActionClip> getAll() {
        return Collections.unmodifiableList(CLIPS.values().stream().toList());
    }
}
