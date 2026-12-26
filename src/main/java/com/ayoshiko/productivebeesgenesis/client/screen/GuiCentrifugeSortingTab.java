package com.ayoshiko.productivebeesgenesis.client.screen;

import mekanism.client.SpecialColors;
import mekanism.client.gui.IGuiWrapper;
import mekanism.client.gui.element.GuiElement.ButtonBackground;
import mekanism.client.gui.element.GuiInsetElement;
import mekanism.client.render.MekanismRenderer;
import mekanism.common.Mekanism;
import mekanism.common.MekanismLang;
import mekanism.common.network.to_server.PacketGuiInteract;
import mekanism.common.tile.factory.TileEntityFactory;
import mekanism.common.util.MekanismUtils;
import mekanism.common.util.MekanismUtils.ResourceType;
import mekanism.common.util.text.BooleanStateDisplay.OnOff;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import org.jetbrains.annotations.NotNull;

/** Centers the factory sorting state text like Mekanism 10.7. */
public final class GuiCentrifugeSortingTab extends GuiInsetElement<TileEntityFactory<?>> {

	public GuiCentrifugeSortingTab(IGuiWrapper gui, TileEntityFactory<?> tile) {
		super(MekanismUtils.getResource(ResourceType.GUI, "sorting.png"), gui, tile,
				-26, 62, 35, 18, true);
		setButtonBackground(ButtonBackground.DEFAULT);
		setTooltip(Tooltip.create(MekanismLang.AUTO_SORT.translate()));
	}

	@Override
	public void drawBackground(@NotNull GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTicks) {
		super.drawBackground(guiGraphics, mouseX, mouseY, partialTicks);
		ForgeGuiCompat.drawScrollingString(this, guiGraphics,
				OnOff.of(dataSource.isSorting()).getTextComponent(), 0, 24,
				ForgeGuiCompat.TextAlignment.CENTER, titleTextColor(), 3, false);
	}

	@Override
	protected void colorTab(GuiGraphics guiGraphics) {
		MekanismRenderer.color(guiGraphics, SpecialColors.TAB_FACTORY_SORT);
	}

	@Override
	public void onClick(double mouseX, double mouseY, int button) {
		Mekanism.packetHandler().sendToServer(new PacketGuiInteract(
				PacketGuiInteract.GuiInteraction.AUTO_SORT_BUTTON, dataSource));
	}
}
