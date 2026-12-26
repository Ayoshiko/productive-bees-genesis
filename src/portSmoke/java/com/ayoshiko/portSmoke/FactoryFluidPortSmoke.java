package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.IMekCentrifugeTile;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeNbtKeys;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext;
import com.ayoshiko.productivebeesgenesis.recipe.ApiaryShapedRecipe;
import java.util.List;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import mekanism.api.NBTConstants;
import mekanism.common.tile.interfaces.ISideConfiguration;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.ModList;

import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** Exercise the Forge BlockEntityTag path across a change in the server's fluid tank mode. */
final class FactoryFluidPortSmoke {
	private static final String MULTI = MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS;
	private static final String NATIVE = NBTConstants.FLUID_TANKS;

	private FactoryFluidPortSmoke() {}

	static void verifyCrafting(ServerLevel level) {
		var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
		boolean previous = mode.get();
		try {
			var key = ResourceLocation.parse("productivebeesgenesis:factory/advanced/mek_centrifuge");
			var recipe = (ApiaryShapedRecipe) level.getRecipeManager().byKey(key).orElseThrow();
			var block = ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get();
			var target = ModBlocks.ADVANCED_MEK_CENTRIFUGE_FACTORY.get();
			var water = new FluidStack(Fluids.WATER, 117);
			water.getOrCreateTag().putString("variant", "craft");
			var tail = new FluidStack(water, 73);
			var source = factory(block, true, null);
			var tanks = source.getFluidTanks(null);
			int last = tanks.size() - 1;
			tanks.get(0).setStack(water.copy());
			tanks.get(last).setStack(tail.copy());
			var sparse = pack(source);
			for (boolean multi : List.of(true, false)) {
				mode.set(multi);
				var result = craft(level, recipe, sparse, true);
				var placed = factory(target, multi, result);
				var upgraded = placed.getFluidTanks(null);
				check(!held(placed) && upgraded.stream().mapToInt(t -> t.getFluidAmount()).sum() == 190
						&& result.contains(MULTI) == multi && (multi ? water.isFluidStackIdentical(upgraded.get(0).getFluid())
						&& upgraded.get(1).isEmpty() && tail.isFluidStackIdentical(upgraded.get(last).getFluid())
						: new FluidStack(water, 190).isFluidStackIdentical(upgraded.get(0).getFluid())),
						"Crafting lost a sparse position or changed the fluid variant, multi=" + multi);
			}
			tanks.get(last).setStack(new FluidStack(Fluids.LAVA, 73));
			craft(level, recipe, pack(source), false);
			mode.set(true);
			for (var mutation : List.of("missing", "outside", "narrow", "duplicate", "negative", "variant", "quantity", "backup")) {
				var bad = sparse.copy();
				var entry = bad.getList(NATIVE, Tag.TAG_COMPOUND).getCompound(1);
				switch (mutation) {
					case "missing" -> entry.remove(NBTConstants.TANK);
					case "outside" -> entry.putInt(NBTConstants.TANK, last + 1);
					case "narrow" -> entry.putShort(NBTConstants.TANK, (short) last);
					case "duplicate" -> entry.putInt(NBTConstants.TANK, 0);
					case "negative" -> entry.putInt(NBTConstants.TANK, -1);
					case "variant" -> entry.getCompound(NBTConstants.STORED).getCompound("Tag").putString("variant", "changed");
					case "quantity" -> entry.getCompound(NBTConstants.STORED).putLong("Amount", 73L);
					case "backup" -> bad.getCompound(MULTI).putInt("count", last);
				}
				craft(level, recipe, bad, false);
			}
			tanks.get(last).setEmpty();
			check(OutputCustody.of(source).localFluid(last).handoffLocalFluid(tail, 100, FluidStack.EMPTY,
					"factory-tank:" + last, () -> { throw new IllegalStateException("receipt unavailable"); }, () -> {
						tanks.get(last).setStack(tail.copy());
						throw new IllegalStateException("partial local delivery");
					}) == 100, "Missing crafting receipt");
			var receipt = pack(source);
			mode.set(false);
			craft(level, recipe, receipt, false);
			mode.set(true);
			var result = craft(level, recipe, receipt, true);
			check(receipt.get("output_custody").equals(result.get("output_custody")), "Crafting changed an unverified receipt");
			var upgraded = factory(target, true, result);
			check(OutputCustody.of(upgraded).localFluidBlocked(last), "Missing receipt at the original tank");
			((ISideConfiguration) upgraded).getEjector().tickServer();
			var restored = factory(target, true, pack(upgraded));
			((ISideConfiguration) restored).getEjector().tickServer();
			check(!held(restored) && !OutputCustody.of(restored).blocked()
					&& water.isFluidStackIdentical(restored.getFluidTanks(null).get(0).getFluid())
					&& new FluidStack(tail, 100).isFluidStackIdentical(restored.getFluidTanks(null).get(last).getFluid())
					&& restored.getFluidTanks(null).stream().mapToInt(t -> t.getFluidAmount()).sum() == 217,
					"Crafting changed or replayed a local receipt");
			verifyNativeOnly(block, water);
		} finally {
			mode.set(previous);
		}
	}

	private static CompoundTag craft(ServerLevel level, ApiaryShapedRecipe recipe, CompoundTag input, boolean accepted) {
		var machine = new ItemStack(ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get());
		machine.addTagElement("BlockEntityTag", input.copy());
		var before = machine.copy();
		var grid = NonNullList.withSize(9, ItemStack.EMPTY);
		for (int i = 0; i < grid.size(); i++) {
			var ingredient = recipe.getIngredients().get(i);
			grid.set(i, ingredient.test(machine) ? machine : ingredient.getItems()[0].copy());
		}
		var container = new TransientCraftingContainer(null, 3, 3, grid);
		check(grid.get(4) == machine && recipe.matches(container, level) == accepted,
				"Unexpected factory recipe match for " + input.get(NATIVE));
		var output = recipe.assemble(container, level.registryAccess());
		check(ItemStack.matches(before, machine) && (accepted ? output.is(ModBlocks.ADVANCED_MEK_CENTRIFUGE_FACTORY.get().asItem())
				: output.isEmpty()), "Unexpected crafting result or mutated machine for " + input.get(NATIVE));
		return accepted ? ItemStack.of(output.save(new CompoundTag())).getTagElement("BlockEntityTag") : null;
	}

	private static void verifyNativeOnly(Block block, FluidStack water) {
		var source = factory(block, false, null);
		source.getFluidTanks(null).get(0).setStack(water.copy());
		var saved = pack(source);
		check(!saved.contains(MULTI) && saved.contains(NATIVE), "Expected a native single-tank item");
		for (boolean multi : List.of(false, true)) {
			var normal = factory(block, multi, saved);
			check(!held(normal) && water.isFluidStackIdentical(normal.getFluidTanks(null).get(0).getFluid()),
					"Native fluid was lost on an ordinary reload");
			for (var mutation : List.of("wide", "duplicate", "metadata", "stored", "missing", "wrong_type")) {
				var bad = saved.copy();
				var entries = bad.getList(NATIVE, Tag.TAG_COMPOUND);
				var entry = entries.getCompound(0);
				switch (mutation) {
					case "wide" -> entry.putInt(NBTConstants.TANK, 256);
					case "duplicate" -> entries.add(entry.copy());
					case "metadata" -> entry.putInt("unrecognized", 3);
					case "stored" -> entry.getCompound(NBTConstants.STORED).putLong("Amount", 117L);
					case "missing" -> entry.remove(NBTConstants.TANK);
					case "wrong_type" -> bad.putString(NATIVE, "original");
				}
				var invalid = factory(block, multi, bad);
				var rebound = pack(invalid);
				check(held(invalid) && bad.get(NATIVE).equals(rebound.get(NATIVE)) && !rebound.contains(MULTI)
						&& held(factory(block, !multi, rebound)) && invalid.getFluidTanks(null).get(0)
						.extract(1, Action.EXECUTE, AutomationType.EXTERNAL).isEmpty(),
						"Malformed native tank escaped or lost evidence: " + mutation + ", multi=" + multi);
			}
		}
	}

	static void verify(Block block) {
		var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
		boolean previous = mode.get();
		try {
			var water = new FluidStack(Fluids.WATER, 117);
			water.getOrCreateTag().putString("variant", "preserved");
			var source = factory(block, true, null);
			var tanks = source.getFluidTanks(null);
			int last = tanks.size() - 1;
			check(last > 1, "No spare physical tanks on " + block);
			verifyCombinedInventory(block, last, water);
			verifyReceipts(block, last, water);
			tanks.get(0).setStack(water.copy());
			var packed = pack(source);
			check(packed.contains(NATIVE) && packed.contains(MULTI), "Missing native or multi-tank record on " + block);
			for (int amount : new int[]{31, water.getAmount()}) {
				var single = factory(block, false, packed);
				check(!held(single), "Matching single tank should be usable on " + block);
				var tank = single.getFluidTanks(null).get(0);
				if (ModList.get().isLoaded("ae2")) WirelessCraftingPortSmoke.verifyFluid(single, water, false);
				var extracted = tank.extract(amount, Action.EXECUTE, AutomationType.EXTERNAL);
				var saved = pack(single);
				check(!saved.contains(MULTI) && water.isFluidEqual(extracted) && extracted.getAmount() == amount,
						"Single mode replayed or held a matching copy on " + block);
				var restored = factory(block, true, saved);
				int remaining = restored.getFluidTanks(null).stream().mapToInt(t -> t.getFluidAmount()).sum();
				check(!held(restored) && remaining + amount == water.getAmount()
						&& (remaining == 0 || water.isFluidEqual(restored.getFluidTanks(null).get(0).getFluid())),
						"Partial or complete drain replayed a stale multi-tank copy on " + block);
			}

			for (var changed : List.of(new FluidStack(water, 86), new FluidStack(Fluids.WATER, 117), FluidStack.EMPTY)) {
				var legacy = factory(block, false, null);
				legacy.getFluidTanks(null).get(0).setStack(changed.copy());
				var stale = legacy.saveWithoutMetadata();
				stale.put(MULTI, packed.get(MULTI).copy());
				var single = factory(block, false, stale);
				checkHeld(single, changed);
				var bounced = pack(single);
				check(bounced.contains(NATIVE) && packed.get(MULTI).equals(bounced.get(MULTI)),
						"Lost drained-tank evidence on " + block);
				checkHeld(factory(block, true, bounced), changed);
			}

			var lava = new FluidStack(Fluids.LAVA, 73);
			tanks.get(last).setStack(lava.copy());
			var sparse = pack(source);
			var downgraded = factory(block, false, sparse);
			checkHeld(downgraded, water);
			var returned = pack(downgraded);
			check(sparse.get(NATIVE).equals(returned.get(NATIVE)), "Single mode discarded sparse positions on " + block);
			var multi = factory(block, true, returned);
			var restored = multi.getFluidTanks(null);
			check(!held(multi) && water.isFluidStackIdentical(restored.get(0).getFluid())
					&& restored.get(1).isEmpty() && lava.isFluidStackIdentical(restored.get(last).getFluid())
					&& ((PbRecipeContext) multi).fluidOutputTankForInsert(lava) == restored.get(last),
					"Multi mode moved a sparse output to an unrelated position on " + block);
			var invalid = sparse.copy();
			invalid.getCompound(MULTI).putInt("count", 1);
			var malformed = factory(block, true, invalid);
			checkHeld(malformed, water);
			check(invalid.get(MULTI).equals(pack(malformed).get(MULTI)), "Lost malformed count on " + block);
			var oldSingle = sparse.copy();
			oldSingle.getList(NATIVE, Tag.TAG_COMPOUND).remove(1);
			var recovered = factory(block, true, oldSingle);
			check(!held(recovered) && lava.isFluidStackIdentical(recovered.getFluidTanks(null).get(1).getFluid()),
					"Could not recover legacy multi-tank rows on " + block);
		} finally {
			mode.set(previous);
		}
	}

	private static void verifyCombinedInventory(Block block, int last, FluidStack water) {
		var source = factory(block, true, null);
		var tanks = source.getFluidTanks(null);
		tanks.get(0).setStack(water.copy());
		tanks.get(last).setStack(new FluidStack(water, 73));
		var saved = pack(source);
		tanks.get(0).getFluid().getTag().putBoolean("changed", true);
		for (boolean integer : List.of(false, true)) {
			var variant = saved.copy();
			for (var entry : variant.getList(NATIVE, Tag.TAG_COMPOUND)) {
				var record = (CompoundTag) entry;
				int index = record.getInt(NBTConstants.TANK);
				if (integer) record.putInt(NBTConstants.TANK, index);
				else record.putByte(NBTConstants.TANK, (byte) index);
			}
			var single = factory(block, false, variant);
			var primary = single.getFluidTanks(null).get(0);
			check(!held(single) && new FluidStack(water, 190).isFluidStackIdentical(primary.getFluid()),
					"Matching sparse tanks did not merge exactly once on " + block + ": " + variant.get(NATIVE));
			check(primary.extract(59, Action.EXECUTE, AutomationType.EXTERNAL).getAmount() == 59,
					"Unable to drain the merged tank on " + block);
			var repacked = pack(single);
			check(!repacked.contains(MULTI) && new FluidStack(water, 131).isFluidStackIdentical(
					factory(block, true, repacked).getFluidTanks(null).get(0).getFluid()), "Merged tank replayed on " + block);
		}
		var incomplete = saved.copy();
		incomplete.getList(NATIVE, Tag.TAG_COMPOUND).remove(1);
		checkHeld(factory(block, false, incomplete), water);
		var invalid = saved.copy();
		invalid.getCompound(MULTI).putInt("count", last);
		checkHeld(factory(block, false, invalid), water);
		checkHeld(factory(block, true, invalid), water);
		var tailOnly = factory(block, true, null);
		tailOnly.getFluidTanks(null).get(last).setStack(water.copy());
		var restored = factory(block, false, pack(tailOnly));
		check(!held(restored) && water.isFluidStackIdentical(restored.getFluidTanks(null).get(0).getFluid()),
				"An empty first tank hid a verified tail on " + block);
	}

	private static void verifyReceipts(Block block, int last, FluidStack water) {
		for (boolean mixed : List.of(false, true)) {
			var source = factory(block, true, null);
			var tail = mixed ? new FluidStack(Fluids.LAVA, 73) : new FluidStack(water, 73);
			int index = mixed ? last : 0;
			var received = mixed ? tail : water;
			int requested = mixed ? 100 : 150;
			var tanks = source.getFluidTanks(null);
			tanks.get(mixed ? 0 : last).setStack((mixed ? water : tail).copy());
			var record = OutputCustody.of(source).localFluid(index);
			check(record.handoffLocalFluid(received, requested, FluidStack.EMPTY, "factory-tank:" + index,
					() -> { throw new IllegalStateException("receipt unavailable"); }, () -> {
						tanks.get(index).setStack(received.copy());
						throw new IllegalStateException("partial local delivery");
					}) == requested, "Missing partial receipt on " + block);
			var single = factory(block, false, pack(source));
			var custody = OutputCustody.of(single);
			if (mixed) {
				checkHeld(single, water);
				((ISideConfiguration) single).getEjector().tickServer();
				var restored = factory(block, true, pack(single));
				((ISideConfiguration) restored).getEjector().tickServer();
				check(!held(restored) && !OutputCustody.of(restored).blocked()
						&& water.isFluidStackIdentical(restored.getFluidTanks(null).get(0).getFluid())
						&& new FluidStack(tail, 100).isFluidStackIdentical(restored.getFluidTanks(null).get(last).getFluid()),
						"Tail receipt was settled against a different tank on " + block);
			} else {
				check(!held(single) && new FluidStack(water, 33).isFluidStackIdentical(custody.localFluid(0).recoveredFluid()),
						"Receipt did not use the original 117 mB on " + block);
				((ISideConfiguration) single).getEjector().tickServer();
				var restored = factory(block, false, pack(single));
				((ISideConfiguration) restored).getEjector().tickServer();
				check(!OutputCustody.of(restored).blocked() && new FluidStack(water, 223).isFluidStackIdentical(
						restored.getFluidTanks(null).get(0).getFluid()), "Incorrectly replayed a primary receipt on " + block);
			}
		}
	}

	private static TileEntityMekanism factory(Block block, boolean multi, CompoundTag saved) {
		ModConfig.SERVER.mekCentrifugeMultiFluidTank.set(multi);
		var factory = (TileEntityMekanism) ((EntityBlock) block).newBlockEntity(BlockPos.ZERO, block.defaultBlockState());
		check((factory.getFluidTanks(null).size() > 1) == multi, "Wrong fluid mode on " + block);
		if (saved != null) factory.load(saved.copy());
		return factory;
	}

	static void verifyBasic() {
		String legacyKey = MekCentrifugeNbtKeys.NBT_KEY_CENTRIFUGE_FLUID;
		var water = new FluidStack(Fluids.WATER, 117);
		water.getOrCreateTag().putString("origin", "primary");
		var tile = basic(new CompoundTag());
		tile.getFluidTanks(null).get(0).setStack(water.copy());
		var data = pack(tile);
		var duplicate = new CompoundTag();
		duplicate.put("Fluid", water.writeToNBT(new CompoundTag()).copy());
		data.put(legacyKey, duplicate);
		for (boolean nativeRecord : List.of(false, true)) {
			var input = data.copy();
			if (!nativeRecord) input.remove(NATIVE);
			var restored = basic(input);
			check(!held(restored) && water.isFluidStackIdentical(restored.getFluidTanks(null).get(0).getFluid())
					&& !pack(restored).contains(legacyKey), "Duplicate basic tank was not retired");
		}
		for (var mutation : List.of("amount", "variant", "empty", "malformed", "slot", "extra")) {
			var conflict = data.copy();
			var old = conflict.getCompound(legacyKey).getCompound("Fluid");
			switch (mutation) {
				case "amount" -> old.putInt("Amount", 163);
				case "variant" -> old.getCompound("Tag").putString("origin", "stale");
				case "empty" -> conflict.put(NATIVE, new net.minecraft.nbt.ListTag());
				case "malformed" -> old.putLong("Amount", 117L);
				case "slot" -> conflict.getList(NATIVE, Tag.TAG_COMPOUND).getCompound(0).putInt(NBTConstants.TANK, 256);
				case "extra" -> old.putString("unsupported", "preserve");
			}
			var heldTile = basic(conflict);
			var repacked = pack(heldTile);
			check(held(heldTile) && heldTile.getFluidTanks(null).get(0).extract(1, Action.EXECUTE, AutomationType.EXTERNAL).isEmpty()
					&& conflict.get(legacyKey).equals(repacked.get(legacyKey)) && conflict.get(NATIVE).equals(repacked.get(NATIVE))
					&& held(basic(repacked)), "Conflicting basic tank escaped or changed after repacking: " + mutation);
		}
	}

	private static TileEntityMekanism basic(CompoundTag saved) {
		var block = ModBlocks.MEK_CENTRIFUGE.get();
		var machine = (TileEntityMekanism) block.newBlockEntity(BlockPos.ZERO, block.defaultBlockState());
		if (!saved.isEmpty()) machine.load(saved.copy());
		return machine;
	}

	private static CompoundTag pack(TileEntityMekanism factory) {
		var item = new ItemStack(factory.getBlockState().getBlock());
		factory.saveToItem(item);
		return ItemStack.of(item.save(new CompoundTag())).getTagElement("BlockEntityTag");
	}

	private static boolean held(TileEntityMekanism tile) {
		return ((PbRecipeContext) tile).hasUnresolvedInput();
	}

	private static void checkHeld(TileEntityMekanism tile, FluidStack expected) {
		var tank = tile.getFluidTanks(null).get(0);
		check(held(tile) && !((IMekCentrifugeTile) tile).productivebeesgenesis$canUpgradeProduction()
				&& tank.extract(1, Action.EXECUTE, AutomationType.EXTERNAL).isEmpty()
				&& tank.extract(1, Action.SIMULATE, AutomationType.INTERNAL).isEmpty()
				&& expected.isFluidStackIdentical(tank.getFluid()), "Changed held inventory on " + tile.getBlockState());
		if (!expected.isEmpty() && ModList.get().isLoaded("ae2")) WirelessCraftingPortSmoke.verifyFluid(tile, expected, true);
	}
}
