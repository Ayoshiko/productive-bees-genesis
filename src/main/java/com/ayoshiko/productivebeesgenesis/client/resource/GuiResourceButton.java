package com.ayoshiko.productivebeesgenesis.client.resource;

import mekanism.client.gui.IGuiWrapper;
import com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.MekanismButton;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/** 保留 MEK 的焦点、声音与点击处理，只替换本窗口的按钮材质和文字色。 */
class GuiResourceButton extends MekanismButton {
	GuiResourceButton(IGuiWrapper gui, int x, int y, int width, int height, Component text, IClickable click) {
		super(gui, x, y, width, height, text, click);
	}
	@Override public void drawBackground(GuiGraphics graphics, int mx, int my, float partial) {
		ResourceGuiTextures.button(graphics, relativeX, relativeY, width, height, !active ? 2 : isMouseOver(mx, my) || isFocused() ? 1 : 0);
	}
	@Override protected int getButtonTextColor(int mx, int my) { return active ? 0xFFF5F5F5 : 0xFFABABAB; }

	@Override protected void drawButtonText(GuiGraphics graphics, int mx, int my) {
		int maxWidth = width - 6;
		int textWidth = getFont().width(getMessage());
		float scale = (float) maxWidth / Math.max(1, textWidth);
		// Keep lightly oversized translations fully visible. Long names retain native scrolling.
		if (scale >= 1F || scale < 0.7F) {
			super.drawButtonText(graphics, mx, my);
			return;
		}
		graphics.pose().pushPose();
		try {
			graphics.pose().translate(relativeX + 3, relativeY + height / 2F - 4F * scale, 0);
			graphics.pose().scale(scale, scale, 1);
			graphics.drawString(getFont(), getMessage(), 0, 0, getButtonTextColor(mx, my), true);
		} finally {
			graphics.pose().popPose();
		}
	}
}
