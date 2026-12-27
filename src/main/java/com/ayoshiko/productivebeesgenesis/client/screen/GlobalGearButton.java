package com.ayoshiko.productivebeesgenesis.client.screen;

import mekanism.client.gui.IGuiWrapper;
import mekanism.client.gui.element.GuiElement;
import com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.MekanismButton;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.NotNull;

/**
	 * 全配置页全局齿轮按钮（无需标记物品即可使用）
	 * <br/>
	 * 普通点击：打开应用到全部直连条目的数量编辑器；
	 * Shift+点击：切换过滤后所有蜜脾的全量无限拉取。
	 */
final class GlobalGearButton extends MekanismButton {

	private boolean unlimitedAllFallback;

	GlobalGearButton(IGuiWrapper gui, int x, int y, Runnable configureCallback, Runnable toggleCallback) {
		super(gui, x, y, AeInputConfigLayout.GEAR_SIZE, AeInputConfigLayout.GEAR_SIZE, Component.empty(),
			(element, mouseX, mouseY) -> {
			if (Screen.hasShiftDown()) {
				toggleCallback.run();
			} else {
				configureCallback.run();
			}
			return true;
		});
		setButtonBackground(GuiElement.ButtonBackground.DEFAULT);
		visible = true;
		active = true;
	}

	void setUnlimitedAllFallback(boolean active) {
		this.unlimitedAllFallback = active;
	}

	@Override
	protected void drawButtonText(@NotNull GuiGraphics guiGraphics, int mouseX, int mouseY) {
		if (!visible) return;
		StockGearButton.drawGear(guiGraphics, relativeX, relativeY, isMouseOver(mouseX, mouseY), false, unlimitedAllFallback);
	}
}
