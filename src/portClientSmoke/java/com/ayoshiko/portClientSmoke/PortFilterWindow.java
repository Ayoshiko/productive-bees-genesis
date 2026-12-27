package com.ayoshiko.portClientSmoke;

import com.ayoshiko.productivebeesgenesis.client.screen.AeInputButton;
import com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.MekanismButton;
import com.ayoshiko.productivebeesgenesis.client.screen.GhostItemWidget;
import com.ayoshiko.productivebeesgenesis.client.screen.GuiAeInputConfig;
import com.ayoshiko.productivebeesgenesis.client.screen.GuiMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.client.screen.OutputSlotWidget;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2InputFilter;
import com.mojang.blaze3d.platform.NativeImage;
import mekanism.client.gui.element.GuiElement;
import mekanism.client.gui.element.tab.window.GuiSideConfigurationTab;
import mekanism.client.gui.element.text.GuiTextField;
import mekanism.client.gui.element.window.GuiSideConfiguration;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.lib.transmitter.TransmissionType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.io.IOException;
import java.util.Collection;

import static com.ayoshiko.portClientSmoke.PortFilterMultiplayerSmoke.check;

/** Interact with the actual Mekanism side tab, Genesis controls and ghost slots. */
final class PortFilterWindow {
    private GuiMekCentrifuge screen;
    private GuiAeInputConfig window;

    void open(GuiMekCentrifuge machine) {
        screen = machine;
        click(single(machine.children(), GuiSideConfigurationTab.class));
        var side = single(machine.getWindows(), GuiSideConfiguration.class);
        side.setCurrentType(TransmissionType.ITEM);
        var input = single(side.children(), AeInputButton.class);
        input.refreshState();
        click(input);
        window = single(machine.getWindows(), GuiAeInputConfig.class);
        check(window.children().stream().filter(GhostItemWidget.class::isInstance).count() == 18, "Expected 18 ghost slots");
    }

    private static <T> T single(Collection<?> controls, Class<T> type) {
        var matches = controls.stream().filter(type::isInstance).map(type::cast).toList();
        check(matches.size() == 1, "Expected a single " + type.getSimpleName() + ", got " + matches.size());
        return matches.get(0);
    }

    private static void click(GuiElement button) {
        check(button.visible && button.active, "Inactive GUI button " + button.getClass());
        button.onClick(button.getX() + 2, button.getY() + 2, 0);
    }

    void control(String text) {
        var button = window.children().stream().filter(MekanismButton.class::isInstance)
                .filter(element -> text.equals(element.getMessage().getString())).findFirst().orElseThrow(
                        () -> new AssertionError("Missing filter control " + text));
        click(button);
    }

    private GhostItemWidget ghost(int index) {
        return window.children().stream().filter(GhostItemWidget.class::isInstance).map(GhostItemWidget.class::cast)
                .filter(slot -> slot.getSlotIndex() == index).findFirst().orElseThrow();
    }

    private MekanismButton gear(int slot) {
        var marker = ghost(Math.max(0, slot));
        return single(window.children().stream().filter(button -> button.visible && button.getWidth() == 16
                && button.getHeight() == 16 && (slot < 0 ? button.getY() < marker.getY() - 18
                : button.getY() == marker.getY() - 18 && button.getX() == marker.getX())).toList(), MekanismButton.class);
    }

    private GuiWindow openGear(int slot, long initial) {
        var button = gear(slot);
        check(window.mouseClickedNested(button.getX() + 8, button.getY() + 8, 0) == button, "Gear did not receive the click");
        var editor = single(screen.getWindows().stream().filter(candidate -> candidate.children().stream()
                .anyMatch(GuiTextField.class::isInstance)).toList(), GuiWindow.class);
        var field = single(editor.children(), GuiTextField.class);
        check(field.getText().equals(Long.toString(initial)), "Wrong initial amount for gear " + slot);
        return editor;
    }

    void checkGlobalGear() {
        var editor = openGear(-1, 1);
        editor.close();
        check(!screen.getWindows().contains(editor), "Global editor remained open");
    }

    void editAmount(int slot, long initial, long amount) {
        var editor = openGear(slot, initial);
        single(editor.children(), GuiTextField.class).setText(Long.toString(amount));
        var apply = Component.translatable("productivebeesgenesis.gui.ae_input_amount.apply").getString();
        click(single(editor.children().stream().filter(child -> apply.equals(child.getMessage().getString())).toList(),
                MekanismButton.class));
        check(!screen.getWindows().contains(editor), "Amount editor did not submit and close");
    }

    boolean atLastPage() {
        if (ghost(15).isEmpty() || !ghost(0).isEmpty()) return false;
        check(ghost(15).visible && visibleOutputs() == 16, "Last page must have 16 usable cells");
        for (int i = 16; i < 18; i++) {
            var invalid = ghost(i);
            check(!invalid.visible && invalid.isEmpty() && !window.acceptGhostIngredient(new ItemStack(Items.COBBLESTONE),
                    invalid.getX() + 4, invalid.getY() + 4), "Out-of-range ghost target on the last page");
        }
        return true;
    }

    private long visibleOutputs() {
        return window.children().stream().filter(OutputSlotWidget.class::isInstance).filter(slot -> slot.visible).count();
    }

    boolean atFirstPage() {
        return !ghost(0).isEmpty() && ghost(1).isEmpty() && !ghost(2).isEmpty() && ghost(15).isEmpty()
                && ghost(16).visible && ghost(17).visible && visibleOutputs() == 18;
    }

    boolean empty() {
        return window.children().stream().filter(GhostItemWidget.class::isInstance).map(GhostItemWidget.class::cast)
                .allMatch(GhostItemWidget::isEmpty);
    }

    boolean newEntryVisible() {
        return !ghost(PortFilterFixture.NEW_SLOT).isEmpty() && ghost(0).isEmpty();
    }

    void addEntry() {
        var slot = ghost(PortFilterFixture.NEW_SLOT);
        check(slot.isEmpty() && window.acceptGhostIngredient(new ItemStack(Items.COBBLESTONE), slot.getX() + 4,
                slot.getY() + 4) && !slot.isEmpty(), "Expected an accepted ghost ingredient");
    }

    Ae2InputFilter filter(Minecraft client) {
        check(client.screen == screen && client.player.containerMenu == screen.getMenu() && screen.getWindows().contains(window)
                && screen.getMenu().getTileEntity() == client.level.getBlockEntity(PortFilterFixture.POS), "Lost the original menu");
        return screen.getMenu().getTileEntity().productivebeesgenesis$getAeInputFilter();
    }

    void capture(Minecraft client, String name) throws IOException {
        try (var image = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
            image.writeToFile(client.gameDirectory.toPath().resolve(name + ".png"));
            if (name.equals("filter-first-page")) {
                double scale = client.getWindow().getGuiScale();
                verifyGear(image, scale, gear(-1), true);
                verifyGear(image, scale, gear(0), true);
                verifyGear(image, scale, gear(2), false);
            }
        }
    }

    // Sample the final framebuffer, including the button background. A valid texture
    // can still disappear if it is drawn in the wrong Mekanism layer.
    private static void verifyGear(NativeImage image, double scale, GuiElement button, boolean unlimited) {
        int metal = 0;
        int badge = 0;
        for (int y = 1; y < 15; y++) {
            for (int x = 1; x < 15; x++) {
                int rgba = image.getPixelRGBA((int) ((button.getX() + x + 0.5) * scale),
                        (int) ((button.getY() + y + 0.5) * scale));
                int red = rgba & 255;
                int green = rgba >> 8 & 255;
                int blue = rgba >> 16 & 255;
                if (blue >= 170 && green >= 130 && red >= 85) metal++;
                if (green >= 200 && red < 50 && blue < 50) badge++;
            }
        }
        check(metal >= 40 && (badge > 0) == unlimited,
                "Missing gear or incorrect unlimited state, metal=" + metal + ", badge=" + badge);
    }
}
