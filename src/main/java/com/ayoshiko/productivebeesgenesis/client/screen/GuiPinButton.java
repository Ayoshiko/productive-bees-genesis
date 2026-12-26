package com.ayoshiko.productivebeesgenesis.client.screen;

import mekanism.client.gui.IGuiWrapper;
import mekanism.client.gui.element.button.MekanismButton;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

public final class GuiPinButton extends MekanismButton {
    public static final int WIDTH = 16;
    private final PinnableGuiWindow window;

    public GuiPinButton(IGuiWrapper gui, int x, int y, PinnableGuiWindow window) {
        super(gui, x, y, WIDTH, 8, Component.empty(), window::togglePinned, null);
        this.window = window;
        updateHint();
    }

    private void updateHint() {
        Component hint = Component.translatable(window.isPinned() ? "designer.window_unpin" : "designer.window_pin");
        setMessage(hint);
        setTooltip(Tooltip.create(hint));
    }

    @Override
    public void onClick(double mouseX, double mouseY, int button) {
        super.onClick(mouseX, mouseY, button);
        updateHint();
    }

    @Override
    protected void drawButtonText(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = relativeX + WIDTH / 2;
        int y = relativeY;
        int color = window.isPinned() ? 0xFF196D34 : 0xFF454545;
        if (window.isPinned()) {
            graphics.fill(x - 2, y + 1, x + 3, y + 2, color);
            graphics.fill(x - 1, y + 2, x + 2, y + 4, color);
            graphics.fill(x - 3, y + 4, x + 4, y + 5, color);
            graphics.fill(x, y + 5, x + 1, y + 7, color);
        } else {
            graphics.fill(x - 4, y + 4, x - 1, y + 5, color);
            graphics.fill(x - 1, y + 1, x, y + 7, color);
            graphics.fill(x, y + 3, x + 3, y + 6, color);
            graphics.fill(x + 3, y + 2, x + 4, y + 7, color);
        }
    }
}
