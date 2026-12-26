package com.ayoshiko.productivebeesgenesis.client.screen;

import mekanism.client.gui.GuiMekanism;
import mekanism.client.gui.IGuiWrapper;
import mekanism.client.gui.element.tab.window.GuiWindowCreatorTab;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData;
import net.minecraft.resources.ResourceLocation;
import java.util.function.Supplier;

public abstract class PinnableGuiWindowCreatorTab<D, E extends PinnableGuiWindowCreatorTab<D,E>> extends GuiWindowCreatorTab<D,E> {
    protected PinnableGuiWindowCreatorTab(ResourceLocation texture, IGuiWrapper gui, D source,
            int x, int y, int width, int height, boolean left, Supplier<E> supplier) {
        super(texture, gui, source, x, y, width, height, left, supplier);
    }
    @Override protected final GuiWindow createWindow() { return createWindow(getNextWindowData()); }
    protected abstract GuiWindow createWindow(SelectedWindowData data);
    protected abstract SelectedWindowData getNextWindowData();

    /** Reattach the existing window on resize, or open its saved pin once on first initialization. */
    public final void restorePinnedWindow(boolean openSaved) {
        if (!(gui() instanceof GuiMekanism<?> screen)) return;
        SelectedWindowData owner = getNextWindowData();
        for (GuiWindow window : screen.getWindows()) {
            if (window instanceof PinnableGuiWindow child && child.belongsTo(owner)) {
                adoptWindows(window);
                disableTab();
                return;
            }
        }
        if (openSaved && visible && active && PinnableGuiWindow.wasPinned(owner)) {
            super.onClick(0, 0, 0);
        }
    }
}
