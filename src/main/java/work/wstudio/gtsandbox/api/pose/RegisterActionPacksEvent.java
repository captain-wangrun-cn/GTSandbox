package work.wstudio.gtsandbox.api.pose;

import net.minecraftforge.eventbus.api.Event;

/**
 * 扩展动作包注册事件（由 Forge 事件总线派发，对齐 {@code RegisterModelsEvent}）。
 * 附属 Mod 可监听此事件并通过 {@link #register(ActionClip)} 注册 {@code ext:<addonId>/<name>} 动作包。
 */
public class RegisterActionPacksEvent extends Event {

    /** 注册一个扩展动作片段至全局目录。 */
    public void register(ActionClip clip) {
        ActionClipCatalog.register(clip);
    }
}
