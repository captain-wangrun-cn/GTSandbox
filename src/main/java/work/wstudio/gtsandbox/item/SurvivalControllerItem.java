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
    public String getDisplayTagKey() {
        return "gtsandbox.tag.survival";
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip, TooltipFlag flag) {
        String label = getSelectedLabel(stack);
        int safeMode = this.isQuickModeAllowed(getQuickMode(stack)) ? getQuickMode(stack) : MODE_GOTO;
        Component targetText = label.isEmpty()
                ? Component.translatable("gtsandbox.item.survival.target_auto")
                : Component.literal(label);
        tooltip.add(Component.translatable("gtsandbox.item.survival.header"));
        tooltip.add(Component.translatable("gtsandbox.item.survival.target", targetText));
        tooltip.add(Component.translatable(
                "gtsandbox.item.controller.quick_mode",
                Component.translatable(getQuickModeTranslationKey(safeMode))));
        tooltip.add(Component.translatable("gtsandbox.item.survival.tip_claim"));
        tooltip.add(Component.translatable("gtsandbox.item.survival.tip_limit"));
    }
}
