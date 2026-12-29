package work.wstudio.gtsandbox.client.gui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;

/**
 * 深色终端风格的纯图形滑动开关（Switch）控件，无文字标签：
 * <ul>
 *     <li>开启态：柔和翡翠绿轨道 + 右侧亮白滑块；</li>
 *     <li>关闭态：低饱和淡蓝灰轨道 + 左侧柔和浅灰滑块。</li>
 * </ul>
 */
public class TerminalSwitch extends AbstractButton {

    private boolean checked;
    private final Runnable onToggle;

    public TerminalSwitch(int x, int y, int width, int height,
                          boolean checked, Component narrationTitle, Runnable onToggle) {
        super(x, y, width, height, narrationTitle);
        this.checked = checked;
        this.onToggle = onToggle;
    }

    public boolean isChecked() {
        return this.checked;
    }

    public void setChecked(boolean checked) {
        this.checked = checked;
    }

    @Override
    public void onPress() {
        this.checked = !this.checked;
        this.onToggle.run();
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int x = this.getX();
        int y = this.getY();
        int w = this.getWidth();
        int h = this.getHeight();
        boolean hovered = this.isActive() && this.isHoveredOrFocused();

        // 1. 轨道颜色：开为绿，关为淡色
        int trackBg;
        int trackBorder;
        if (!this.isActive()) {
            trackBg = 0x80242B3B;
            trackBorder = 0x60384259;
        } else if (this.checked) {
            trackBg = hovered ? 0xFF289E6F : 0xFF1F825B;
            trackBorder = hovered ? 0xFF6CF5BF : 0xFF45E6A8;
        } else {
            trackBg = hovered ? 0xFF3E4A63 : 0xFF323C52;
            trackBorder = hovered ? 0xFF6B7C9E : 0xFF51607D;
        }

        // 2. 绘制圆角轨道（四角裁 1px 呈现胶囊轮廓）
        graphics.fill(x + 1, y, x + w - 1, y + h, trackBg);
        graphics.fill(x, y + 1, x + w, y + h - 1, trackBg);

        // 轨道圆角描边
        graphics.fill(x + 1, y, x + w - 1, y + 1, trackBorder);
        graphics.fill(x + 1, y + h - 1, x + w - 1, y + h, trackBorder);
        graphics.fill(x, y + 1, x + 1, y + h - 1, trackBorder);
        graphics.fill(x + w - 1, y + 1, x + w, y + h - 1, trackBorder);

        // 3. 滑块（开在右、关在左）
        int pad = 2;
        int knobSize = Math.max(6, h - pad * 2);
        int knobX = this.checked ? (x + w - pad - knobSize) : (x + pad);
        int knobY = y + (h - knobSize) / 2;

        int knobColor;
        int knobHighlight;
        if (!this.isActive()) {
            knobColor = 0xFF7D879C;
            knobHighlight = 0xFF8F99AD;
        } else if (this.checked) {
            knobColor = 0xFFF2FFF9;
            knobHighlight = 0xFFFFFFFF;
        } else {
            knobColor = hovered ? 0xFFD9E1F2 : 0xFFB8C3D9;
            knobHighlight = hovered ? 0xFFEBF0FA : 0xFFCFD8EA;
        }

        // 滑块轻微底影
        graphics.fill(knobX + 1, knobY + knobSize, knobX + knobSize, knobY + knobSize + 1, 0x44000000);
        // 滑块主体与顶部高光
        graphics.fill(knobX, knobY, knobX + knobSize, knobY + knobSize, knobColor);
        graphics.fill(knobX, knobY, knobX + knobSize, knobY + 1, knobHighlight);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput narrationElementOutput) {
        this.defaultButtonNarrationText(narrationElementOutput);
    }
}
