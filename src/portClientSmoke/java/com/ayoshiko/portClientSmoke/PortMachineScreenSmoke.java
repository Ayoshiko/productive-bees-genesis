package com.ayoshiko.portClientSmoke;

import com.ayoshiko.productivebeesgenesis.apiary.MekApiaryContainer;
import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.apiary.client.GuiFeederTab;
import com.ayoshiko.productivebeesgenesis.apiary.client.GuiMekApiary;
import com.ayoshiko.productivebeesgenesis.apiary.client.GuiPbUpgradeTab;
import com.ayoshiko.productivebeesgenesis.client.resource.GuiResourceTab;
import com.ayoshiko.productivebeesgenesis.client.resource.GuiResourceWindow;
import com.ayoshiko.productivebeesgenesis.client.resource.ResourceMachinePanel;
import com.ayoshiko.productivebeesgenesis.client.screen.CentrifugeInputReturnButton;
import com.ayoshiko.productivebeesgenesis.client.screen.GuiMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.init.ModMenuTypes;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.menu.MekCentrifugeContainer;
import com.ayoshiko.productivebeesgenesis.resource.ResourceAccount;
import com.ayoshiko.productivebeesgenesis.resource.ResourceExactAmounts;
import com.ayoshiko.productivebeesgenesis.resource.ResourceInventoryDelta;
import com.ayoshiko.productivebeesgenesis.resource.ResourceKey;
import com.ayoshiko.productivebeesgenesis.resource.ResourceMenuSync;
import com.ayoshiko.productivebeesgenesis.resource.ResourceOutputStatus;
import com.ayoshiko.productivebeesgenesis.resource.ResourceProductionDelta;
import com.ayoshiko.productivebeesgenesis.resource.ResourceProductionSnapshot;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import com.mojang.blaze3d.systems.RenderSystem;
import mekanism.client.gui.GuiMekanism;
import mekanism.client.gui.element.gauge.GuiGauge;
import mekanism.common.inventory.container.SelectedWindowData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import org.lwjgl.opengl.GL11;

import java.io.IOException;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Render real machine widgets without opening a world. The fixture supplies menu replies and never sends packets. */
final class PortMachineScreenSmoke {
    private final Minecraft client;
    private final GuiGraphics graphics;
    private final Map<String, Object> evidence;
    private final Inventory inventory = new Inventory(null);
    private final ResourceAccount.Reference source = new ResourceAccount.Reference(new UUID(1, 2), 1);
    private final ResourceInventoryDelta.Publisher balances = new ResourceInventoryDelta.Publisher();
    private final ResourceProductionDelta.Publisher production = new ResourceProductionDelta.Publisher();

    PortMachineScreenSmoke(Minecraft client, GuiGraphics graphics, Map<String, Object> evidence) {
        this.client = client;
        this.graphics = graphics;
        this.evidence = evidence;
    }

    void verify() throws ReflectiveOperationException, IOException {
        var title = client.screen;
        check(client.getConnection() == null && client.player == null, "Machine fixture needs the offline title screen");
        // ContainerScreen.tick requires a live player. Complete all rendering within this one GUI frame.
        try {
            var block = ModBlocks.MEK_CENTRIFUGE.get();
            var tile = (TileEntityMekCentrifuge) block.newBlockEntity(BlockPos.ZERO, block.defaultBlockState());
            var menu = new MekCentrifugeContainer<>(ModMenuTypes.MEK_CENTRIFUGE, 11, inventory, tile) {
                @Override public boolean isRemote() { return true; }
                @Override protected void openInventory(Inventory inv) {}
                @Override protected void addContainerTrackers() {}
                @Override public void setSelectedWindow(SelectedWindowData data) {}
            };
            var screen = new GuiMekCentrifuge(menu, inventory, block.getName());
            client.setScreen(screen);
            widget(screen, CentrifugeInputReturnButton.class);
            widget(screen, GuiPbUpgradeTab.class);
            capture(screen, "port-centrifuge");
            verifyResourceWindow(screen, title);

            var apiary = ModBlocks.MEK_APIARY.get();
            var hive = (TileEntityMekApiary) apiary.newBlockEntity(BlockPos.ZERO, apiary.defaultBlockState());
            var apiaryMenu = new MekApiaryContainer(ModMenuTypes.MEK_APIARY, 12, inventory, hive) {
                @Override public boolean isRemote() { return true; }
                @Override protected void openInventory(Inventory inv) {}
                @Override protected void addContainerTrackers() {}
                @Override public void setSelectedWindow(SelectedWindowData data) {}
            };
            var hiveScreen = new GuiMekApiary<>(apiaryMenu, inventory, apiary.getName());
            client.setScreen(hiveScreen);
            widget(hiveScreen, GuiResourceTab.class);
            widget(hiveScreen, GuiPbUpgradeTab.class);
            widget(hiveScreen, GuiFeederTab.class);
            capture(hiveScreen, "port-apiary");
        } finally {
            client.setScreen(title);
        }
    }

    private void verifyResourceWindow(GuiMekCentrifuge screen, Screen title) throws ReflectiveOperationException, IOException {
        var tab = widget(screen, GuiResourceTab.class);
        tab.onClick(tab.getX() + 5, tab.getY() + 5, 0);
        var window = screen.getWindows().stream().filter(GuiResourceWindow.class::isInstance)
                .map(GuiResourceWindow.class::cast).findFirst().orElseThrow(() -> new AssertionError("Missing resource window"));
        var gauge = window.children().stream().filter(GuiGauge.class::isInstance)
                .map(GuiGauge.class::cast).findFirst().orElseThrow(() -> new AssertionError("Missing chemical gauge"));
        var chemical = ResourceKey.chemical(ResourceLocation.tryParse("mekanism:hydrogen"));
        var request = GuiResourceWindow.class.getDeclaredMethod("request");
        request.setAccessible(true);
        var first = reply((ResourceMenuSync.Request) request.invoke(window), chemical, 50);
        ResourceMachinePanel.accept(first);
        check(gauge.visible && gauge.getScaledLevel() == 21, "Initial resource directory was not displayed");

        // Mimic Mekanism's JEI detour. The very same window must resume receiving server updates.
        screen.switchingToJEI = true;
        client.setScreen(title);
        client.setScreen(screen);
        screen.switchingToJEI = false;
        check(screen.getWindows().contains(window), "Returning from the recipe viewer lost the resource window");
        var second = reply((ResourceMenuSync.Request) request.invoke(window), chemical, 75);
        ResourceMachinePanel.accept(second);
        ResourceMachinePanel.accept(first);
        check(gauge.getScaledLevel() == 32, "Resource window lost its subscription or accepted a stale reply");
        var mixed = (ResourceMenuSync.Request) request.invoke(window);
        ResourceMachinePanel.accept(new ResourceMenuSync.Reply(mixed, first.status(), source, 100,
                balances.update(Map.of(chemical, 75, ResourceTypes.FE, 1000000), mixed.revision()), 1,
                ResourceMenuSync.EmcRecipient.NONE, new ResourceProductionDelta(mixed.productionRevision(), false, 5000, List.of())));
        click(window, "sort.name");
        var cells = window.children().stream().flatMap(child -> child.children().stream())
                .filter(child -> child.getWidth() == 18 && child.getHeight() == 18).toList();
        check(cells.size() >= 2, "Missing resource grid cells");
        cells.get(1).onClick(cells.get(1).getX() + 1, cells.get(1).getY() + 1, 0);
        check(!gauge.visible, "Idle stored energy was sorted ahead of a producing chemical");
        cells.get(0).onClick(cells.get(0).getX() + 1, cells.get(0).getY() + 1, 0);
        check(gauge.visible && gauge.getScaledLevel() == 32, "Production sort failed to select the active chemical");
        evidence.put("resourceRateSortIgnoresIdleBalances", true);
        capture(screen, "port-resources");
        var gap = (ResourceMenuSync.Request) request.invoke(window);
        ResourceMachinePanel.accept(new ResourceMenuSync.Reply(gap, first.status(), source, 100,
                balances.update(Map.of(chemical, 25), gap.revision()), 1, ResourceMenuSync.EmcRecipient.NONE,
                new ResourceProductionDelta(gap.productionRevision() + 2, false, 5000, List.of())));
        var retry = (ResourceMenuSync.Request) request.invoke(window);
        check(retry.revision() == 0 && retry.productionRevision() == 0 && !gauge.visible,
                "Broken resource delta retained an unconfirmed balance");
        ResourceMachinePanel.accept(new ResourceMenuSync.Reply(retry, first.status(), source, 100,
                balances.update(Map.of(ResourceTypes.EMC, ResourceExactAmounts.MAX_VALUE), retry.revision()), 1,
                ResourceMenuSync.EmcRecipient.NONE, ResourceProductionDelta.empty()));
        check(!gauge.visible && ((ResourceMenuSync.Request) request.invoke(window)).revision() != 0,
                "Resource window failed to recover with maximum EMC");
        evidence.put("resourceWindowResumeAndDeltaRecovery", true);
    }

    private static void click(GuiResourceWindow window, String key) {
        var label = I18n.get("resource.productivebeesgenesis." + key);
        var button = window.children().stream().filter(child -> child.getMessage().getString().equals(label))
                .findFirst().orElseThrow(() -> new AssertionError("Missing resource control " + key));
        button.onClick(button.getX() + 1, button.getY() + 1, 0);
    }

    private ResourceMenuSync.Reply reply(ResourceMenuSync.Request request, ResourceKey chemical, int amount) {
        var status = new ResourceOutputStatus(ResourceOutputStatus.State.READY, true, 1, List.of());
        var sample = new ResourceProductionSnapshot.Entry(chemical, BigInteger.valueOf(250),
                ResourceProductionSnapshot.State.PRODUCING);
        return new ResourceMenuSync.Reply(request, status, source, 100,
                balances.update(Map.of(chemical, amount), request.revision()), 1, ResourceMenuSync.EmcRecipient.NONE,
                production.update(new ResourceProductionSnapshot(5000, List.of(sample)), request.productionRevision()));
    }

    private static <T> T widget(Screen screen, Class<T> type) {
        var matches = screen.children().stream().filter(type::isInstance).map(type::cast).toList();
        check(matches.size() == 1, "Expected exactly one " + type.getSimpleName() + " on " + screen.getClass().getName());
        return matches.get(0);
    }

    private void capture(GuiMekanism<?> screen, String name) throws IOException {
        check(client.screen == screen, "Another screen replaced " + name);
        graphics.flush();
        RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
        graphics.pose().pushPose();
        try {
            screen.render(graphics, -1, -1, 0);
            graphics.flush();
            try (var image = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
                image.writeToFile(client.gameDirectory.toPath().resolve(name + ".png"));
            }
            evidence.put(name, screen.width + "x" + screen.height);
        } finally {
            graphics.pose().popPose();
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
