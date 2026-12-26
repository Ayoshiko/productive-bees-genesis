package com.ayoshiko.productivebeesgenesis.client.resource;

import mekanism.client.gui.IGuiWrapper;
import mekanism.client.gui.element.tab.GuiConfigTypeTab;
import mekanism.client.gui.element.window.GuiSideConfiguration;
import mekanism.common.lib.transmitter.TransmissionType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/** One side mask covers gases, infusions, pigments and slurries on Forge 1.20.1. */
public final class GuiChemicalConfigTab extends GuiConfigTypeTab {
    private static final Component LABEL = Component.translatable("resource.productivebeesgenesis.sides.type.chemical");

    public GuiChemicalConfigTab(IGuiWrapper gui, int x, int y, GuiSideConfiguration<?> owner, boolean left) {
        super(gui, TransmissionType.GAS, x, y, owner, left);
    }

    @Override
    public void renderToolTip(GuiGraphics graphics, int mouseX, int mouseY) {
        displayTooltips(graphics, mouseX, mouseY, LABEL);
    }
}
