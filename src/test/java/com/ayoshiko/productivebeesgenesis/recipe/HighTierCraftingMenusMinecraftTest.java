package com.ayoshiko.productivebeesgenesis.recipe;

import appeng.api.config.Settings;
import appeng.api.config.SortDir;
import appeng.api.config.SortOrder;
import appeng.api.config.ViewItems;
import appeng.api.storage.ILinkStatus;
import appeng.api.storage.MEStorage;
import appeng.api.upgrades.IUpgradeInventory;
import appeng.api.util.IConfigManager;
import appeng.api.util.KeyTypeSelection;
import appeng.helpers.WirelessCraftingTerminalMenuHost;
import appeng.menu.me.items.WirelessCraftingTermMenu;
import appeng.menu.slot.CraftingTermSlot;
import appeng.parts.reporting.CraftingTerminalPart;
import appeng.util.inv.AppEngInternalInventory;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.GameRules;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 使用正式配方、工作台和无线合成终端的菜单；只替代服务端世界、玩家连接与 AE 网络。 */
@Tag("minecraft")
class HighTierCraftingMenusMinecraftTest extends MachinePatternTestSupport {
    @ParameterizedTest
    @CsvSource({"supreme,cosmic,apiary", "cosmic,infinite,apiary",
            "supreme,cosmic,centrifuge", "cosmic,infinite,centrifuge"})
    void filledUpgradeAtTableAndReopenedWirelessGrid(String from, String to, String family) throws Exception {
        var machineItem = BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(
                "productivebeesgenesis:" + from + "_extra_mek_" + family + "_factory")).orElseThrow();
        var source = tile(machineItem);
        source.getInventorySlots(null).get(2).setStack(content(Items.DIAMOND, 43, 11));
        var tanks = tanks(source);
        tanks.getLast().setStack(honey(777, 2));
        var packed = dismantled(source, machineItem);
        var file = Path.of("src/generated/resources/data/productivebeesgenesis/recipe/factory", to,
                "extra_mek_" + family + ".json");
        if (!Files.isRegularFile(file)) file = Path.of("../..").resolve(file);
        var recipe = (ApiaryShapedRecipe) Recipe.CODEC.parse(registries.createSerializationContext(JsonOps.INSTANCE),
                JsonParser.parseString(Files.readString(file))).getOrThrow();
        List<ItemStack> grid = new ArrayList<>();
        for (var ingredient : recipe.getIngredients()) {
            var stack = ingredient.isEmpty() ? ItemStack.EMPTY : ingredient.getItems()[0].copy();
            grid.add(stack.is(machineItem) ? packed.copy() : stack);
        }
        var input = CraftingInput.of(3, 3, grid);
        var level = level(recipe);
        var expected = recipe.assemble(input, registries);
        assertFalse(expected.isEmpty());
        assertEquals(777, fluidAmount(expected));
        var server = mock(MinecraftServer.class);
        var recipes = level.getRecipeManager();
        when(level.getServer()).thenReturn(server);
        when(server.getRecipeManager()).thenReturn(recipes);
        when(level.getGameRules()).thenReturn(new GameRules());
        when(level.enabledFeatures()).thenReturn(FeatureFlags.DEFAULT_FLAGS);
        var player = mock(ServerPlayer.class);
        when(player.level()).thenReturn(level);
        player.connection = mock(ServerGamePacketListenerImpl.class);
        var table = new CraftingMenu(1, new Inventory(player), ContainerLevelAccess.create(level, BlockPos.ZERO));
        for (int i = 0; i < grid.size(); i++) table.getSlot(i + 1).set(grid.get(i).copy());
        assertTrue(ItemStack.matches(expected, table.getSlot(0).getItem()), "workbench preview");

        var carrier = mock(Player.class);
        when(carrier.level()).thenReturn(level);
        when(carrier.getCommandSenderWorld()).thenReturn(level);
        var inventory = new Inventory(carrier);
        when(carrier.getInventory()).thenReturn(inventory);
        var host = mock(WirelessCraftingTerminalMenuHost.class);
        var matrix = new AppEngInternalInventory(9);
        var storage = mock(MEStorage.class, CALLS_REAL_METHODS);
        var upgrades = mock(IUpgradeInventory.class);
        when(host.getSubInventory(CraftingTerminalPart.INV_CRAFTING)).thenReturn(matrix);
        when(host.getInventory()).thenReturn(storage);
        when(host.getUpgrades()).thenReturn(upgrades);
        when(host.getLinkStatus()).thenReturn(ILinkStatus.ofDisconnected(null));
        when(host.getKeyTypeSelection()).thenReturn(new KeyTypeSelection(() -> {}, type -> true));
        when(host.getConfigManager()).thenReturn(IConfigManager.builder(() -> {})
                .registerSetting(Settings.SORT_BY, SortOrder.NAME).registerSetting(Settings.VIEW_MODE, ViewItems.ALL)
                .registerSetting(Settings.SORT_DIRECTION, SortDir.ASCENDING).build());
        for (int i = 0; i < grid.size(); i++) matrix.setItemDirect(i, grid.get(i).copy());
        for (int session = 0; session < 2; session++) {
            var wireless = new WirelessCraftingTermMenu(session + 2, inventory, host);
            wireless.slotsChanged(null);
            var output = wireless.slots.stream().filter(CraftingTermSlot.class::isInstance).findFirst().orElseThrow();
            assertTrue(ItemStack.matches(expected, output.getItem()), "wireless crafting terminal preview");
            for (int i = 0; i < grid.size(); i++) assertTrue(ItemStack.matches(grid.get(i), matrix.getStackInSlot(i)));
        }
    }
}
