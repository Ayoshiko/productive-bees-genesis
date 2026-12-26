package com.ayoshiko.productivebeesgenesis.client.screen;

import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.config.WindowPositionConfigSection;
import com.ayoshiko.productivebeesgenesis.inventory.CustomWindowData;
import mekanism.client.gui.IGuiWrapper;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData;
import org.lwjgl.glfw.GLFW;

import java.util.Map;

/** Backports the 10.7 pin state without sharing Mekanism's native UPGRADE/UNSPECIFIED keys. */
public class PinnableGuiWindow extends GuiWindow {
    private final SelectedWindowData data;
    private boolean pinned;

    public PinnableGuiWindow(IGuiWrapper gui, int x, int y, int width, int height, SelectedWindowData data) {
        super(gui, x, y, width, height, data);
        this.data = data;
        pinned = wasPinned(data);
    }

    private static WindowPositionConfigSection.Entry settings(SelectedWindowData data) {
        if (!(data instanceof CustomWindowData custom) || !ModConfig.CLIENT_SPEC.isLoaded()) return null;
        String name = custom.productivebeesgenesis$getCustomSaveName();
        return name == null ? null : ModConfig.CLIENT.windowPositions.getEntry(name);
    }

    static boolean wasPinned(SelectedWindowData data) {
        var entry = settings(data);
        return entry != null && entry.pinned.get();
    }

    boolean belongsTo(SelectedWindowData owner) {
        // Multiple Genesis windows intentionally use the same Mekanism window type and index.
        return data == owner;
    }

    public boolean isPinned() {
        return pinned;
    }

    public void togglePinned() {
        var entry = settings(data);
        if (entry == null || ModConfig.CLIENT.update(Map.of(entry.pinned, !pinned))) {
            pinned = !pinned;
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // Let Escape reach the next unpinned window or close the container itself.
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && pinned) return false;
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
}
