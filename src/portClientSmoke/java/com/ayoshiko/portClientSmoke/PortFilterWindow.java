package com.ayoshiko.portClientSmoke;

import com.ayoshiko.productivebeesgenesis.client.screen.AeInputButton;
import com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.MekanismButton;
import com.ayoshiko.productivebeesgenesis.client.screen.GhostItemWidget;
import com.ayoshiko.productivebeesgenesis.client.screen.GuiAeInputConfig;
import com.ayoshiko.productivebeesgenesis.client.screen.GuiMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.client.screen.OutputSlotWidget;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2InputFilter;
import mekanism.client.gui.element.GuiElement;
import mekanism.client.gui.element.tab.window.GuiSideConfigurationTab;
import mekanism.client.gui.element.window.GuiSideConfiguration;
import mekanism.common.lib.transmitter.TransmissionType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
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
        }
    }
}
