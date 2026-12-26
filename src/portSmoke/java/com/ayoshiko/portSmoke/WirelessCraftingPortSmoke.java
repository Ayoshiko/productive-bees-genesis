package com.ayoshiko.portSmoke;

import appeng.api.config.Actionable;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.MEStorage;
import appeng.capabilities.Capabilities;
import appeng.core.definitions.AEItems;
import appeng.crafting.pattern.AECraftingPattern;
import appeng.helpers.WirelessCraftingTerminalMenuHost;
import appeng.menu.me.items.WirelessCraftingTermMenu;
import appeng.menu.slot.CraftingTermSlot;
import appeng.parts.reporting.CraftingTerminalPart;
import java.util.List;
import mekanism.api.RelativeSide;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fluids.FluidStack;

import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** Keep AE2 class references out of the optional-free workbench and installer checks. */
final class WirelessCraftingPortSmoke {
	private WirelessCraftingPortSmoke() {}

	static void verifyFluid(TileEntityMekanism tile, FluidStack fluid, boolean held) {
		var side = RelativeSide.RIGHT.getDirection(tile.getDirection());
		var storage = tile.getCapability(Capabilities.STORAGE, side).orElseThrow(AssertionError::new);
		var key = AEFluidKey.of(fluid);
		var listed = new KeyCounter();
		storage.getAvailableStacks(listed);
		long expected = held ? 0 : fluid.getAmount();
		check(listed.get(key) == expected && storage.extract(key, fluid.getAmount(), Actionable.SIMULATE,
				IActionSource.empty()) == expected, "Wrong ME fluid inventory on " + tile.getBlockState() + " held=" + held);
		if (held) {
			check(storage.extract(key, 1, Actionable.MODULATE, IActionSource.empty()) == 0,
					"ME extracted a held fluid on " + tile.getBlockState());
		}
	}

	static void verify(FakePlayer player, List<ItemStack> grid, ItemStack expected, CraftingRecipe recipe) {
		ResourceLocation key = recipe.getId();
		for (boolean substitute : List.of(false, true)) {
			ItemStack[] inputs = grid.stream().map(ItemStack::copy).toArray(ItemStack[]::new);
			var encoded = PatternDetailsHelper.encodeCraftingPattern(recipe, inputs, expected.copy(), substitute, true);
			var saved = ItemStack.of(encoded.save(new CompoundTag()));
			var pattern = new AECraftingPattern(AEItemKey.of(saved), player.level());
			check(pattern.getOutputs().length == 1 && pattern.getOutputs()[0].amount() == expected.getCount()
					&& AEItemKey.of(expected).equals(pattern.getOutputs()[0].what()), "Wrong AE2 pattern result for " + key);
			var sparse = pattern.getSparseInputs();
			for (int i = 0; i < grid.size(); i++) {
				var stack = grid.get(i);
				check(stack.isEmpty() ? sparse[i] == null : sparse[i] != null && AEItemKey.of(stack).equals(sparse[i].what()),
						"AE2 pattern changed input " + i + " of " + key);
			}
		}
		var terminal = AEItems.WIRELESS_CRAFTING_TERMINAL.stack();
		for (int session = 0; session < 2; session++) {
			player.getInventory().setItem(0, terminal);
			// The isolated server has no powered grid. Supply empty storage, retaining AE2's real matrix and item NBT.
			var host = new WirelessCraftingTerminalMenuHost(player, 0, terminal, (who, menu) -> {}) {
				@Override public MEStorage getInventory() { return () -> Component.literal("Empty test grid"); }
			};
			var matrix = host.getSubInventory(CraftingTerminalPart.INV_CRAFTING);
			if (session == 0) {
				for (int i = 0; i < grid.size(); i++) matrix.setItemDirect(i, grid.get(i).copy());
			}
			var menu = new WirelessCraftingTermMenu(session + 2, player.getInventory(), host);
			menu.slotsChanged(null);
			var output = menu.slots.stream().filter(CraftingTermSlot.class::isInstance).findFirst().orElseThrow();
			check(ItemStack.matches(expected, output.getItem()), "Wrong wireless preview for " + key + " session " + session);
			for (int i = 0; i < grid.size(); i++) {
				check(ItemStack.matches(grid.get(i), matrix.getStackInSlot(i)), "Wireless grid changed input " + i + " of " + key);
			}
			host.saveChanges();
			terminal = ItemStack.of(terminal.save(new CompoundTag()));
		}
	}
}
