package work.wstudio.gtsandbox.client.gui;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * 控制面板自绘 8x8 像素功能图标常量与组合辅助类（仅客户端使用）。
 * <p>
 * 贴图位于 {@code assets/gtsandbox/textures/font/ui_icons.png}，与 {@link SilverKeyIcons}
 * 共用 {@code gtsandbox:silver} 字体命名空间，占用私用码位 {@code U+E200..U+E221}
 * （与键盘键帽 {@code U+E100..U+E139} 严格隔离）。
 */
public final class UiIcons {

    // ==================== 第 0 行（U+E200..U+E209）：行首分类与通用图标 ====================
    public static final String SCALE = "\uE200";       // 体型（上下身高箭头）
    public static final String MODEL = "\uE201";       // 模型（立方体）
    public static final String PACE = "\uE202";        // 步伐（双脚印）
    public static final String POSTURE = "\uE203";     // 姿态（小人轮廓）
    public static final String SOUND = "\uE204";       // 声音（喇叭开启）
    public static final String SOUND_MUTE = "\uE205";  // 声音（喇叭静音）
    public static final String MOVE = "\uE206";        // 移动（准星）
    public static final String INTERACT = "\uE207";    // 互动（张开手掌）
    public static final String MANAGE = "\uE208";      // 管理（齿轮）
    public static final String REFRESH = "\uE209";     // 刷新/重载（循环箭头）

    // ==================== 第 1 行（U+E210..U+E21B）：列表指示与操作图标 ====================
    public static final String SELECT = "\uE210";      // 选中标记（▶ 三角）
    public static final String RUSH = "\uE211";        // 奔袭（闪电）
    public static final String FOLLOW = "\uE212";      // 跟随（链环）
    public static final String STOP = "\uE213";        // 停止（实心方块）
    public static final String SHOULDER = "\uE214";    // 放肩（肩膀小人）
    public static final String RELEASE = "\uE215";     // 放下（向下落点）
    public static final String THROW = "\uE216";       // 抛出（抛物线箭头）
    public static final String CLIMB = "\uE217";       // 攀爬（阶梯）
    public static final String TP_HERE = "\uE218";     // 传到前方（→|）
    public static final String TP_THERE = "\uE219";    // 传到身边（|→）
    public static final String FALL_DMG = "\uE21A";    // 摔落伤害（羽毛）
    public static final String DELETE = "\uE21B";      // 删除实体（垃圾桶）

    // ==================== 第 2 行（U+E220..U+E221）：扩展状态徽章 ====================
    public static final String EXTERNAL = "\uE220";    // 外置模型包（箱体+加号）
    public static final String CONFIRM = "\uE221";     // 二次确认（对勾）

    /** 图标与紧随文字之间的像素估算余量（按钮内边距保护） */
    private static final int ICON_TEXT_PADDING_PX = 18;

    private UiIcons() {
    }

    /**
     * 构造指定 ChatFormatting 颜色的 8x8 UI 图标组件。
     */
    public static MutableComponent icon(String glyph, ChatFormatting color) {
        return SilverKeyIcons.icon(glyph, color);
    }

    /**
     * 构造「图标 + 空格 + 标签文字」组件，自动在文字前切回原版默认字体。
     */
    public static MutableComponent label(String glyph, ChatFormatting iconColor,
                                         String text, ChatFormatting textColor) {
        return Component.empty()
                .append(icon(glyph, iconColor))
                .append(SilverKeyIcons.text(" "))
                .append(SilverKeyIcons.text(text, textColor));
    }

    /**
     * 构造带窄窗口防裁切保护的按钮文案：
     * 按钮宽度足够时显示「图标 + 文字」，宽度过窄时自动省略前缀图标保留文字。
     */
    public static Component buttonLabel(Font font, int buttonWidth,
                                        String glyph, ChatFormatting iconColor,
                                        String text, ChatFormatting textColor) {
        if (font.width(text) + ICON_TEXT_PADDING_PX <= buttonWidth) {
            return label(glyph, iconColor, text, textColor);
        }
        return SilverKeyIcons.text(text, textColor);
    }
}
