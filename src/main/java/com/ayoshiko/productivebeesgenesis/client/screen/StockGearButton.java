package com.ayoshiko.productivebeesgenesis.client.screen;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.MekanismButton;
import mekanism.client.gui.IGuiWrapper;
import mekanism.client.gui.element.GuiElement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

import java.util.function.IntConsumer;

/** Per-slot controls and the two-state cog shared with the global amount button. */
final class StockGearButton extends MekanismButton {
	// AE2 15.4 has no COG icons. Render each frame at native GUI resolution.
	private static final ResourceLocation GEAR = ResourceLocation.fromNamespaceAndPath(ProductiveBeesGenesis.MOD_ID,
			"textures/gui/ae_input_gear.png");

	private boolean networkStock;
	private boolean unlimited;
	private final int slotIndex;

	StockGearButton(IGuiWrapper gui, int x, int y, int size, int slotIndex,
			IntConsumer configureCallback, IntConsumer toggleUnlimitedCallback,
			IntConsumer toggleNetworkStockCallback, IntConsumer configureReserveCallback) {
		super(gui, x, y, size, size, Component.empty(), (element, mouseX, mouseY) -> {
			return false;
		});
		setButtonBackground(GuiElement.ButtonBackground.DEFAULT);
		visible = false;
		this.configureCallback = configureCallback;
		this.toggleUnlimitedCallback = toggleUnlimitedCallback;
		this.toggleNetworkStockCallback = toggleNetworkStockCallback;
		this.configureReserveCallback = configureReserveCallback;
		this.slotIndex = slotIndex;
	}

	private final IntConsumer configureCallback;
	private final IntConsumer toggleUnlimitedCallback;
	private final IntConsumer toggleNetworkStockCallback;
	private final IntConsumer configureReserveCallback;

	@Override
	public mekanism.client.gui.element.GuiElement mouseClickedNested(double mouseX, double mouseY, int button) {
		if (!visible || !active || !isMouseOver(mouseX, mouseY)) return null;
		if (button != 0 && button != 1) return null;
		if (Screen.hasShiftDown() && button == 1) {
			configureReserveCallback.accept(slotIndex);
		} else if (Screen.hasShiftDown()) {
			toggleUnlimitedCallback.accept(slotIndex);
		} else if (button == 1) {
			toggleNetworkStockCallback.accept(slotIndex);
		} else {
			configureCallback.accept(slotIndex);
		}
		return this;
	}

	void setNetworkStock(boolean networkStock) {
		this.networkStock = networkStock;
	}

	void setUnlimited(boolean unlimited) {
		this.unlimited = unlimited;
	}

	@Override
	protected void drawButtonText(@NotNull GuiGraphics guiGraphics, int mouseX, int mouseY) {
		if (!visible) return;
		drawGear(guiGraphics, relativeX, relativeY, isMouseOver(mouseX, mouseY), networkStock, unlimited);
	}

	// Mekanism 10.4 draws button backgrounds after renderWidget, so use the foreground layer.
	static void drawGear(GuiGraphics guiGraphics, int x, int y, boolean hovered, boolean networkStock, boolean unlimited) {
		int size = AeInputConfigLayout.GEAR_SIZE;
		int frameY = networkStock || unlimited || hovered ? size : 0;
		guiGraphics.blit(GEAR, x, y, 0, frameY, size, size, size, size * 2);
		if (unlimited) {
			var font = Minecraft.getInstance().font;
			guiGraphics.drawString(font, "∞", x + size - font.width("∞") - 1, y + size - font.lineHeight, 0x00FF00, true);
		} else if (networkStock) {
			guiGraphics.fill(x + 5, y + 13, x + 11, y + 15, 0xFFFFD84A);
		}
	}
}
