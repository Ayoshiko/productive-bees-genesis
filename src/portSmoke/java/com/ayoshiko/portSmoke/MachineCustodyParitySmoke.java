package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.MekCompatHooks;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext;
import com.ayoshiko.productivebeesgenesis.recipe.ApiaryShapedRecipe;
import com.google.gson.JsonArray;
import java.util.List;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.interfaces.ISideConfiguration;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;

/** Regression cases involving a physical output position that no longer exists after migration. */
final class MachineCustodyParitySmoke {
	private MachineCustodyParitySmoke() {}

	static void verify(ServerLevel level, JsonArray checks) {
		verifyInvalidRecords(level);
		checks.add("Malformed output records retain their original NBT without replaying valid prefixes or half-decoded assets");
		verifySingleTank(level);
		checks.add("Single-tank reload settles partial and empty tail receipts once, retains manual resolution and rejects orphaning recipes");
		if (MekCompatHooks.isEvolvedMekanismLoaded()) {
			verifyShrinkingRecipe(level);
			checks.add("Shrinking apiary recipe avoids occupied receipt positions, rejects removed ones and retains oversized tagged stacks");
		}
	}

	private static void verifyInvalidRecords(ServerLevel level) {
		var source = machine(ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get());
		var custody = OutputCustody.of(source);
		custody.retainItem(new ItemStack(Items.DIAMOND, 5), "neighbor");
		custody.localFluid(0).retainFluid(water(1), 81, "tank");
		var invalid = custody.save(level.registryAccess());
		var records = invalid.getList("local", Tag.TAG_COMPOUND);
		records.add(records.getCompound(0).copy());
		for (int pass = 0; pass < 2; pass++) {
			if (pass == 1) records.getCompound(1).putString("location", "fluid:1"); // Same UUID, different tank.
			var copy = machine(ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get());
			var restored = OutputCustody.of(copy);
			restored.load(level.registryAccess(), invalid.copy());
			tick(copy);
			check(restored.blocked() && restored.sequence() == null && restored.requests().size() == 1
					&& copy.getInventorySlots(null).stream().allMatch(slot -> slot.isEmpty())
					&& copy.getFluidTanks(null).stream().allMatch(tank -> tank.isEmpty())
					&& invalid.equals(restored.save(level.registryAccess())), "Malformed record replayed a prefix on pass " + pass);
		}
		var broken = invalid.getCompound("external").copy();
		broken.putInt("version", 2); // Missing source debit proof after a complete, otherwise valid header.
		custody.load(level.registryAccess(), broken.copy());
		check(custody.blocked() && custody.sequence() == null && custody.amount() == 0 && custody.recoveredItem().isEmpty()
				&& broken.equals(custody.save(level.registryAccess())), "Partial output record leaked an active asset");
	}

	private static void verifySingleTank(ServerLevel level) {
		var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
		var block = ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get();
		var recipe = recipe(level, "advanced/mek_centrifuge");
		for (int accepted : List.of(0, 73)) {
			mode.set(true);
			var source = machine(block);
			var tanks = source.getFluidTanks(null);
			int last = tanks.size() - 1;
			check(last > 0, "Missing tail tank");
			if (accepted > 0) tanks.get(0).setStack(water(117));
			var receipt = OutputCustody.of(source).localFluid(last);
			check(receipt.handoffLocalFluid(water(1), 100, FluidStack.EMPTY, "tank:" + last,
					() -> { throw new IllegalStateException("receipt unavailable"); }, () -> {
						if (accepted > 0) tanks.get(last).setStack(water(accepted));
						throw new IllegalStateException("delivery interrupted");
					}) == 100, "No unresolved tail receipt");
			var original = pack(source);
			mode.set(false);
			craft(level, recipe, original, false);
			var single = unpack(original);
			var restored = OutputCustody.of(single);
			check(!((PbRecipeContext) single).hasUnresolvedInput() && single.getFluidTanks(null).size() == 1
					&& restored.request(receipt.sequence()).amount() == 100 - accepted,
					"Single-tank migration failed to verify the original tail amount " + accepted);
			// Save before the first ticker to exercise the verified-but-unreturned state as well.
			single = unpack(pack(single));
			tick(single);
			var reloaded = unpack(pack(single));
			tick(reloaded);
			check(OutputCustody.of(reloaded).requests().isEmpty()
					&& water(accepted > 0 ? 217 : 100).isFluidStackIdentical(reloaded.getFluidTanks(null).get(0).getFluid()),
					"Single-tank migration lost or replayed a tail receipt, accepted=" + accepted);
			mode.set(true);
			receipt.resolve(receipt.sequence(), accepted);
			var manual = unpack(pack(source));
			tick(manual);
			check(OutputCustody.of(manual).requests().isEmpty() && water(100).isFluidStackIdentical(manual.getFluidTanks(null).get(last).getFluid()),
					"Manual settlement was lost during reload");
		}
	}

	private static void verifyShrinkingRecipe(ServerLevel level) {
		var recipe = recipe(level, "quantum/mek_apiary");
		var source = (TileEntityMekApiary) machine(((BlockItem) recipe.getIngredients().get(4).getItems()[0].getItem()).getBlock());
		var outputs = source.getOutputSlots();
		var last = outputs.size() - 1;
		var cargo = new ItemStack(Items.DIAMOND, 4096);
		cargo.getOrCreateTag().putString("identity", "tail");
		outputs.get(last).setStack(cargo.copy());
		var custody = OutputCustody.of(source);
		custody.localItem(0).retainItem(new ItemStack(Items.EMERALD, 7), "slot:0");
		var result = (TileEntityMekApiary) unpack(craft(level, recipe, pack(source), true));
		var after = result.getOutputSlots();
		check(after.size() <= last && after.get(0).isEmpty() && ItemStack.matches(cargo, after.get(1).getStack()),
				"Shrinking recipe moved the tail into a reserved position");
		tick(result);
		check(OutputCustody.of(result).requests().isEmpty() && ItemStack.matches(new ItemStack(Items.EMERALD, 7), after.get(0).getStack())
				&& ItemStack.matches(cargo, after.get(1).getStack()), "Shrinking recipe changed the retained item");
		custody.localItem(last).retainItem(new ItemStack(Items.GOLD_INGOT), "slot:" + last);
		craft(level, recipe, pack(source), false);
	}

	static ApiaryShapedRecipe recipe(ServerLevel level, String name) {
		return (ApiaryShapedRecipe) level.getRecipeManager().byKey(ResourceLocation.parse("productivebeesgenesis:factory/" + name)).orElseThrow();
	}

	static ItemStack craft(ServerLevel level, ApiaryShapedRecipe recipe, ItemStack input, boolean accepted) {
		var before = input.copy();
		var grid = NonNullList.withSize(9, ItemStack.EMPTY);
		for (int i = 0; i < grid.size(); i++) {
			var ingredient = recipe.getIngredients().get(i);
			if (ingredient.isEmpty()) continue;
			grid.set(i, ingredient.test(input) ? input : ingredient.getItems()[0].copy());
		}
		var container = new TransientCraftingContainer(null, 3, 3, grid);
		check(grid.get(4) == input && recipe.matches(container, level) == accepted, "Unexpected machine match " + recipe.getId());
		var output = recipe.assemble(container, level.registryAccess());
		check(ItemStack.matches(input, before) && !output.isEmpty() == accepted, "Unexpected machine assembly " + recipe.getId());
		return output;
	}

	static TileEntityMekanism machine(Block block) {
		return (TileEntityMekanism) ((EntityBlock) block).newBlockEntity(BlockPos.ZERO, block.defaultBlockState());
	}

	static ItemStack pack(TileEntityMekanism tile) {
		var item = new ItemStack(tile.getBlockState().getBlock());
		tile.saveToItem(item);
		return ItemStack.of(item.save(new CompoundTag()));
	}

	static TileEntityMekanism unpack(ItemStack item) {
		var tile = machine(((BlockItem) item.getItem()).getBlock());
		tile.load(item.getTagElement("BlockEntityTag").copy());
		return tile;
	}

	private static void tick(TileEntityMekanism tile) {
		((ISideConfiguration) tile).getEjector().tickServer();
	}

	private static FluidStack water(int amount) {
		var stack = new FluidStack(Fluids.WATER, amount);
		stack.getOrCreateTag().putString("identity", "custody");
		return stack;
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
