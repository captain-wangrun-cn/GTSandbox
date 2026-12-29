package work.wstudio.gtsandbox.item;

import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 契约控制器（生存模式日常交互道具）：
 * - 半魔半工定位（铜锭 + 紫水晶 + 红石）；
 * - 仅能绑定与控制自己已认领的巨大娘伙伴（可右键无主实体建立契约）；
 * - 仅开放日常陪伴动作（前往/奔袭/跟随/停止/抓取/放肩/攀爬/姿态/步伐/脚步声），
 *   严禁传送、体型缩放、模型更换、删除以及任何全服物理/破坏规则修改。
 */
public class SurvivalControllerItem extends GiantessControllerItem {

    public SurvivalControllerItem(Properties properties) {
        super(properties);
    }

    @Override
    public boolean isSurvivalMode() {
        return true;
    }

    @Override
    public boolean isQuickModeAllowed(int mode) {
        return Math.floorMod(mode, MODE_COUNT) != MODE_TP_LOOK;
    }

    @Override
    public String getDisplayTag() {
        return "[契约控制器]";
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip, TooltipFlag flag) {
        String label = getSelectedLabel(stack);
        int safeMode = this.isQuickModeAllowed(getQuickMode(stack)) ? getQuickMode(stack) : MODE_GOTO;
        tooltip.add(Component.literal("§d生存契约道具 §8· 仅控制已认领伙伴"));
        tooltip.add(Component.literal("§7当前绑定目标：§d" + (label.isEmpty() ? "未指定（自动选最近伙伴）" : label)));
        tooltip.add(Component.literal("§7Shift + 右键快捷：§e" + getQuickModeName(safeMode)));
        tooltip.add(Component.literal("§8• 右键无主巨大娘：建立契约并打开面板"));
        tooltip.add(Component.literal("§8• 仅限陪伴互动（无传送/缩放/改模/删除/规则权限）"));
    }
}
