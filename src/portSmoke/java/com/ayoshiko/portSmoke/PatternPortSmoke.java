package com.ayoshiko.portSmoke;

import appeng.api.inventories.InternalInventory;
import appeng.api.stacks.AEItemKey;
import appeng.api.storage.MEStorage;
import appeng.core.definitions.AEItems;
import appeng.core.definitions.AEParts;
import appeng.crafting.pattern.AECraftingPattern;
import appeng.menu.me.items.PatternEncodingTermMenu;
import appeng.parts.encoding.PatternEncodingTerminalPart;
import com.ayoshiko.productivebeesgenesis.apiary.ItemBlockMekApiary;
import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.IFactoryPbDelegateAccess;
import com.ayoshiko.productivebeesgenesis.mek.ItemBlockMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.mek.MekCompatHooks;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext;
import com.ayoshiko.productivebeesgenesis.mixin.accessor.BasicInventorySlotAccessor;
import com.ayoshiko.productivebeesgenesis.recipe.ApiaryShapedRecipe;
import com.ayoshiko.productivebeesgenesis.util.PbRecipeOutputs;
import com.google.gson.JsonArray;
import com.mojang.authlib.GameProfile;
import cy.jdkdigital.productivebees.common.recipe.CentrifugeRecipe;
import cy.jdkdigital.productivebees.init.ModFluids;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fluids.FluidStack;

import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** Exercises the real AE2 encoding menu with an isolated, unpowered terminal. */
final class PatternPortSmoke {
	private static final String PAID = "productivebeesgenesis_pb_paid_work";
	private static final String PENDING = "productivebeesgenesis_pb_committed_pending";
	private final ServerLevel level;
	private final FakePlayer player;
	private record MergedPattern(ApiaryShapedRecipe recipe, ItemStack result, NonNullList<ItemStack> mixedGrid, int second) {}
	private final List<MergedPattern> mergedCentrifuges = new ArrayList<>();

	private PatternPortSmoke(ServerLevel level) {
		this.level = level;
		player = new FakePlayer(level, new GameProfile(new UUID(0, 126), "[PBG_Pattern]"));
	}

	static void verify(ServerLevel level, JsonArray checks) {
		var probe = new PatternPortSmoke(level);
		var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
		boolean previous = mode.get();
		try {
			if (!previous) mode.set(true);
			int recipes = 0;
			for (var entry : level.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING)) {
				if (entry instanceof ApiaryShapedRecipe recipe && recipe.getId().getNamespace().equals("productivebeesgenesis")
						&& recipe.getId().getPath().startsWith("factory/") && machine(recipe.getResultItem(level.registryAccess()))) {
					probe.upgrade(recipe);
					recipes++;
				}
			}
			int expectedRecipes = 8 + (MekCompatHooks.isMekanismExtrasLoaded() ? 8 : 0)
					+ (MekCompatHooks.isEvolvedMekanismLoaded() ? 10 : 0)
					+ (MekCompatHooks.isEvolvedMekanismExtrasLoaded() ? 8 : 0);
			check(recipes == expectedRecipes, "Expected " + expectedRecipes + " registered factory patterns, found " + recipes);
			checks.add("AE2 terminal encoded fresh and filled inputs for " + recipes + " registered machine upgrades");
			if (MekCompatHooks.isEvolvedMekanismLoaded()) {
				probe.shrinkingApiary();
				checks.add("AE2 rejects a full overclocked apiary when the quantum output area is smaller");
			}
			verifyFrozenCopies();
			probe.paidWork(false);
			probe.paidWork(true);
			checks.add("AE2 pattern and reopened wireless grid retain active, paused and committed paid work with tagged fluid");
			probe.tankMode();
			if (MekCompatHooks.isEvolvedMekanismExtrasLoaded()) {
				check(probe.mergedCentrifuges.size() == 4, "Missing dual-centrifuge patterns");
				checks.add("AE2 rejects all four dual-centrifuge patterns with a repacked mixed-fluid input in single-tank mode");
			}
			checks.add("AE2 rejects mixed or overflowing single-tank patterns without consuming a blank, compatible fluid drains once after reload");
		} finally {
			if (mode.get() != previous) mode.set(previous);
		}
	}

	private static boolean machine(ItemStack stack) {
		return stack.getItem() instanceof ItemBlockMekApiary || stack.getItem() instanceof ItemBlockMekCentrifuge;
	}

	private ApiaryShapedRecipe recipe(String path) {
		var id = ResourceLocation.parse("productivebeesgenesis:factory/" + path);
		return (ApiaryShapedRecipe) level.getRecipeManager().byKey(id).orElseThrow();
	}

	private static NonNullList<ItemStack> grid(ApiaryShapedRecipe recipe) {
		var grid = NonNullList.withSize(9, ItemStack.EMPTY);
		check(recipe.getIngredients().size() == grid.size(), "Unexpected pattern size for " + recipe.getId());
		for (int i = 0; i < grid.size(); i++) {
			var ingredient = recipe.getIngredients().get(i);
			if (ingredient.isEmpty()) continue;
			check(ingredient.getItems().length > 0, "Unresolved ingredient at " + recipe.getId() + " slot " + i);
			grid.set(i, ingredient.getItems()[0].copy());
		}
		return grid;
	}

	private static TileEntityMekanism tile(ItemStack stack) {
		var block = ((BlockItem) stack.getItem()).getBlock();
		var tile = (TileEntityMekanism) ((EntityBlock) block).newBlockEntity(BlockPos.ZERO, block.defaultBlockState());
		var data = stack.getTagElement("BlockEntityTag");
		if (data != null) tile.load(data.copy());
		return tile;
	}

	private static ItemStack pack(TileEntityMekanism tile) {
		var item = new ItemStack(tile.getBlockState().getBlock());
		tile.saveToItem(item);
		return ItemStack.of(item.save(new CompoundTag()));
	}

	private static FluidStack honey(int amount, int identity) {
		var fluid = new FluidStack(ModFluids.HONEY.get(), amount);
		fluid.getOrCreateTag().putInt("identity", identity);
		return fluid;
	}

	private ItemStack encode(ApiaryShapedRecipe recipe, NonNullList<ItemStack> grid, boolean accepted) {
		var id = recipe.getId();
		var before = grid.stream().map(ItemStack::copy).toList();
		var input = new TransientCraftingContainer(null, 3, 3, grid);
		var expected = recipe.assemble(input, level.registryAccess());
		check(recipe.matches(input, level) == accepted && expected.isEmpty() != accepted,
				"Unexpected match or preview for " + id + ", accepted=" + accepted);
		// The part isn't attached to a cable bus. Only storage and dirty callbacks need stand-ins.
		MEStorage storage = () -> Component.literal("Pattern smoke storage");
		var part = new PatternEncodingTerminalPart(AEParts.PATTERN_ENCODING_TERMINAL.asItem()) {
			@Override public ServerLevel getLevel() { return level; }
			@Override public MEStorage getInventory() { return storage; }
			@Override public void markForSave() {}
			@Override public void saveChanges() {}
			@Override public void onChangeInventory(InternalInventory inventory, int slot) {}
		};
		var menu = new PatternEncodingTermMenu(PatternEncodingTermMenu.TYPE, 1, player.getInventory(), part, false);
		var slots = menu.getCraftingGridSlots();
		for (int i = 0; i < grid.size(); i++) menu.setItem(slots[i].index, 1, grid.get(i).copy());
		menu.initializeContents(2, menu.slots.stream().map(slot -> slot.getItem().copy()).toList(), ItemStack.EMPTY);
		var logic = part.getLogic();
		logic.getBlankPatternInv().setItemDirect(0, AEItems.BLANK_PATTERN.stack());
		menu.encode();
		var blank = logic.getBlankPatternInv().getStackInSlot(0);
		var encoded = logic.getEncodedPatternInv().getStackInSlot(0);
		for (int i = 0; i < grid.size(); i++) {
			check(ItemStack.matches(before.get(i), grid.get(i)) && ItemStack.matches(before.get(i), slots[i].getItem()),
					"Pattern changed grid slot " + i + " of " + id);
		}
		if (!accepted) {
			check(ItemStack.matches(AEItems.BLANK_PATTERN.stack(), blank) && encoded.isEmpty(), "Rejected pattern consumed a blank for " + id);
			return ItemStack.EMPTY;
		}
		check(blank.isEmpty() && encoded.getCount() == 1, "Pattern not encoded for " + id);
		var saved = ItemStack.of(encoded.save(new CompoundTag()));
		var pattern = new AECraftingPattern(AEItemKey.of(saved), level);
		var sparse = pattern.getSparseInputs();
		for (int i = 0; i < grid.size(); i++) {
			var stack = before.get(i);
			check(stack.isEmpty() ? sparse[i] == null : sparse[i] != null && AEItemKey.of(stack).equals(sparse[i].what()),
					"Pattern changed encoded input " + i + " of " + id);
		}
		var outputs = pattern.getOutputs();
		check(outputs.length == 1 && outputs[0].amount() == expected.getCount() && AEItemKey.of(expected).equals(outputs[0].what()),
				"Pattern changed recipe result for " + id);
		return ((AEItemKey) outputs[0].what()).toStack(Math.toIntExact(outputs[0].amount()));
	}

	private void upgrade(ApiaryShapedRecipe recipe) {
		var grid = grid(recipe);
		encode(recipe, grid, true);
		var machines = new ArrayList<Integer>();
		for (int i = 0; i < grid.size(); i++) if (machine(grid.get(i))) machines.add(i);
		check(machines.size() == 1 || machines.size() == 2, "Unexpected machine inputs for " + recipe.getId());
		var cargo = new ItemStack(Items.DIAMOND, 512);
		cargo.getOrCreateTag().putInt("identity", 303);
		for (int index = 0; index < machines.size(); index++) {
			int slot = machines.get(index);
			var source = tile(grid.get(slot));
			var tanks = source.getFluidTanks(null);
			tanks.get(0).setStack(honey(1000 * (index + 1), 7));
			if (index == 0) {
				var output = source instanceof TileEntityMekApiary apiary ? apiary.getOutputSlots().get(0)
						: ((PbRecipeContext) source).primaryOutputSlot(0);
				((BasicInventorySlotAccessor) output).productivebeesgenesis$setStackUnchecked(cargo.copy());
			}
			grid.set(slot, pack(source));
		}
		// EMExtras apiaries also consume a centrifuge. Its contents cannot be folded into an apiary.
		boolean auxiliary = machines.size() == 2 && recipe.getResultItem(level.registryAccess()).getItem() instanceof ItemBlockMekApiary;
		if (auxiliary) {
			encode(recipe, grid, false);
			int slot = machines.get(1);
			check(grid.get(slot).getItem() instanceof ItemBlockMekCentrifuge, "Unexpected auxiliary for " + recipe.getId());
			grid.set(slot, recipe.getIngredients().get(slot).getItems()[0].copy());
		}
		var result = encode(recipe, grid, true);
		var restored = tile(result);
		check(restored.getInventorySlots(null).stream().filter(slot -> ItemStack.matches(slot.getStack(), cargo)).count() == 1,
				"Missing or duplicated extended stack for " + recipe.getId());
		var tank = restored.getFluidTanks(null).get(0);
		var expected = honey(machines.size() == 1 || auxiliary ? 1000 : 3000, 7);
		check(expected.isFluidStackIdentical(tank.getFluid()), "Changed honey after encoding " + recipe.getId());
		if (machines.size() == 2 && result.getItem() instanceof ItemBlockMekCentrifuge) {
			int second = machines.get(1);
			var source = tile(grid.get(second));
			var tanks = source.getFluidTanks(null);
			check(tanks.size() > 1, "Missing second centrifuge tank for " + recipe.getId());
			tanks.get(tanks.size() - 1).setStack(honey(500, 8));
			var mixed = grid(recipe);
			mixed.set(machines.get(0), grid.get(machines.get(0)).copy());
			mixed.set(second, pack(source));
			mergedCentrifuges.add(new MergedPattern(recipe, result, mixed, second));
		}
		if (machines.size() == 2 || recipe.getId().getPath().startsWith("factory/basic/")) {
			int slot = machines.get(machines.size() - 1);
			var source = tile(grid.get(slot));
			var custody = OutputCustody.of(source);
			var request = cargo.copyWithCount(13);
			check(custody.quarantineItem(request, "neighbor", new IllegalStateException("receipt unavailable")) == 13,
					"Missing receipt on " + recipe.getId());
			custody.localFluid(0).retainFluid(honey(1, 502), 5_000_000_000L, "local remainder");
			var saved = custody.save(level.registryAccess());
			grid.set(slot, pack(source));
			var upgraded = encode(recipe, grid, machines.size() == 1);
			if (machines.size() == 1) {
				var owner = OutputCustody.of(tile(upgraded));
				check(saved.equals(owner.save(level.registryAccess())) && owner.recoveredItem().isEmpty()
						&& owner.localFluid(0).amount() == 5_000_000_000L
						&& owner.handoffItem(request, "neighbor", () -> { throw new AssertionError("Replayed unknown receipt"); }) == 0,
						"Changed custody on " + recipe.getId());
			}
		}
	}

	private void shrinkingApiary() {
		var recipe = recipe("quantum/mek_apiary");
		var grid = grid(recipe);
		var source = (TileEntityMekApiary) tile(grid.get(4));
		var target = (TileEntityMekApiary) tile(recipe.getResultItem(level.registryAccess()));
		var outputs = source.getOutputSlots();
		check(outputs.size() > target.getOutputSlots().size(), "Expected a smaller quantum apiary output area");
		for (int i = 0; i < outputs.size(); i++) {
			var distinct = new ItemStack(Items.DIAMOND);
			distinct.getOrCreateTag().putInt("identity", i);
			outputs.get(i).setStack(distinct);
		}
		grid.set(4, pack(source));
		encode(recipe, grid, false);
	}

	private void tankMode() {
		var recipe = recipe("advanced/mek_centrifuge");
		var grid = grid(recipe);
		var source = tile(grid.get(4));
		var tanks = source.getFluidTanks(null);
		int last = tanks.size() - 1;
		check(last > 0, "Missing multi-tank source");
		tanks.get(0).setStack(honey(1000, 1));
		tanks.get(last).setStack(honey(2000, 1));
		var compatible = pack(source);
		tanks.get(last).setStack(honey(2000, 2));
		var mixed = pack(source);
		grid.set(4, mixed);
		var multi = tile(encode(recipe, grid, true));
		for (var fluid : List.of(honey(1000, 1), honey(2000, 2))) {
			var route = ((PbRecipeContext) multi).fluidOutputTankForInsert(new FluidStack(fluid, 1));
			check(route != null && fluid.isFluidStackIdentical(route.getFluid()), "Reopened pattern routed to the wrong honey variant");
		}
		tanks.get(0).setStack(honey(Integer.MAX_VALUE, 1));
		tanks.get(last).setStack(honey(Integer.MAX_VALUE, 1));
		var overflow = pack(source);
		ModConfig.SERVER.mekCentrifugeMultiFluidTank.set(false);
		for (var merged : mergedCentrifuges) {
			var single = tile(merged.result()).getFluidTanks(null);
			check(single.size() == 1 && honey(3000, 7).isFluidStackIdentical(single.get(0).extract(3000, Action.EXECUTE, AutomationType.EXTERNAL))
					&& single.get(0).isEmpty(), "Merged tanks did not drain once for " + merged.recipe().getId());
			var held = tile(merged.mixedGrid().get(merged.second()));
			check(((PbRecipeContext) held).hasUnresolvedInput(), "Unresolved mixed fluid not held on " + merged.recipe().getId());
			merged.mixedGrid().set(merged.second(), pack(held));
			encode(merged.recipe(), merged.mixedGrid(), false);
		}
		for (var rejected : List.of(mixed, overflow)) {
			grid.set(4, rejected);
			encode(recipe, grid, false);
		}
		grid.set(4, compatible);
		var one = tile(encode(recipe, grid, true));
		check(one.getFluidTanks(null).size() == 1 && honey(750, 1).isFluidStackIdentical(
				one.getFluidTanks(null).get(0).extract(750, Action.EXECUTE, AutomationType.EXTERNAL)), "Cannot drain combined honey");
		var remainder = tile(pack(one)).getFluidTanks(null).get(0);
		check(honey(2250, 1).isFluidStackIdentical(remainder.extract(3000, Action.EXECUTE, AutomationType.EXTERNAL))
				&& remainder.isEmpty(), "Partial drain was lost or replayed on reloading the pattern output");
	}

	/** Keep the smoke mod in its own package while checking both sides of the private snapshot boundary. */
	private static void verifyFrozenCopies() {
		try {
			var type = Class.forName("com.ayoshiko.productivebeesgenesis.mek.PbCentrifugeRecipeSnapshot$FrozenRecipe")
					.asSubclass(CentrifugeRecipe.class);
			var constructor = type.getDeclaredConstructor(ResourceLocation.class, ItemStack.class, Map.class, FluidStack.class);
			constructor.setAccessible(true);
			var source = honey(100, 501);
			var recipe = constructor.newInstance(ResourceLocation.parse("genesis_port_smoke:frozen"),
					new ItemStack(Items.HONEYCOMB), Map.of(), source);
			source.setAmount(25);
			source.getOrCreateTag().putInt("identity", -1);
			var output = PbRecipeOutputs.fluid(recipe);
			check(honey(100, 501).isFluidStackIdentical(output), "Frozen recipe kept a mutable source fluid");
			output.setAmount(50);
			output.getOrCreateTag().putInt("identity", -2);
			check(honey(100, 501).isFluidStackIdentical(PbRecipeOutputs.fluid(recipe)), "Frozen recipe leaked mutable fluid");
		} catch (ReflectiveOperationException failure) {
			throw new AssertionError("Cannot verify frozen recipe copies", failure);
		}
	}

	private void paidWork(boolean committed) {
		var recipe = recipe("basic/mek_centrifuge");
		var grid = grid(recipe);
		var source = tile(grid.get(4));
		var input = new ItemStack(Items.HONEYCOMB);
		input.getOrCreateTag().putInt("identity", 501);
		var pausedInput = input.copy();
		pausedInput.getOrCreateTag().putInt("identity", 502);
		if (!committed) {
			var slot = ((PbRecipeContext) source).inputSlot(0);
			((BasicInventorySlotAccessor) slot).productivebeesgenesis$setStackUnchecked(input.copy());
		}
		var packed = pack(source);
		var data = packed.getTagElement("BlockEntityTag");
		if (committed) {
			var pending = new CompoundTag();
			pending.putInt("version", 2);
			pending.putInt("process", 0);
			var output = new ItemStack(Items.EMERALD).save(new CompoundTag());
			output.putLong("productivebeesgenesis_count", 3_000_000_000L);
			pending.put("items", list(output));
			pending.put("fluid", honey(1, 501).writeToNBT(new CompoundTag()));
			pending.putLong("fluid_amount", 2_500_000_000L);
			data.put(PENDING, list(pending));
		} else {
			var root = new CompoundTag();
			root.putInt("version", 2);
			var active = work(input, 501);
			active.putInt("process", 0);
			root.put("entries", list(active));
			var paused = new CompoundTag();
			paused.put("work", work(pausedInput, 502));
			paused.putInt("progress", 7);
			paused.putInt("processing_time", 20);
			root.put("paused", list(paused));
			data.put(PAID, root);
			data.putIntArray("productivebeesgenesis_pb_progress", new int[]{20});
			data.putIntArray("productivebeesgenesis_pb_processing_time", new int[]{20});
			data.putByteArray("productivebeesgenesis_pb_processing", new byte[]{1});
		}
		grid.set(4, pack(tile(packed)));
		var result = encode(recipe, grid, true);
		WirelessCraftingPortSmoke.verify(player, grid, result, recipe);
		var key = committed ? PENDING : PAID;
		var restored = tile(result);
		check(((IFactoryPbDelegateAccess) restored).productivebeesgenesis$canUpgradeProduction()
				&& data.get(key).equals(pack(restored).getTagElement("BlockEntityTag").get(key)),
				"Pattern changed paid work or retained it as unreadable data: " + key);
		if (committed) return;

		// The active cycle is fully paid. No power or live recipe is available for a second charge.
		var pos = new BlockPos(4, 110, 4);
		var block = ((BlockItem) result.getItem()).getBlock();
		check(level.isEmptyBlock(pos) && level.setBlockAndUpdate(pos, block.defaultBlockState()), "Cannot place pattern output");
		try {
			var placed = (TileEntityMekanism) level.getBlockEntity(pos);
			var saved = result.getTagElement("BlockEntityTag").copy();
			placed.load(saved);
			var machine = (IFactoryPbDelegateAccess) placed;
			var processor = machine.productivebeesgenesis$getPbProcessor();
			var context = (PbRecipeContext) placed;
			check(processor.hasRetainedInput(input) && processor.hasRetainedInput(pausedInput), "Missing paid input after placement");
			saved.getCompound(PAID).getList("entries", Tag.TAG_COMPOUND).getCompound(0).getCompound("recipe")
					.getCompound("fluid").getCompound("Tag").putInt("identity", -1);
			processor.refreshEnergyAndOpsCache(context);
			check(processor.tryProcessPbRecipe(0, null, 0) && context.inputSlot(0).isEmpty()
					&& processor.hasRetainedInput(pausedInput) && !processor.hasRetainedInput(input), "Paid cycle did not settle exactly once");
			processor.tryProcessPbRecipe(0, null, 0);
			var fluids = placed.getFluidTanks(null).stream().filter(tank -> !tank.isEmpty()).toList();
			check(fluids.size() == 1 && honey(100, 501).isFluidStackIdentical(fluids.get(0).getFluid()),
					"Paid fluid amount or tag changed while settling the encoded upgrade");
		} finally {
			level.removeBlock(pos, false);
		}
	}

	private static ListTag list(CompoundTag entry) {
		var list = new ListTag();
		list.add(entry);
		return list;
	}

	private static CompoundTag work(ItemStack input, int identity) {
		var snapshot = new CompoundTag();
		snapshot.putInt("version", 2);
		snapshot.putString("id", "genesis_port_smoke:retired_pattern");
		snapshot.put("items", new ListTag());
		snapshot.put("fluid", honey(100, identity).writeToNBT(new CompoundTag()));
		var work = new CompoundTag();
		work.put("input", input.save(new CompoundTag()));
		work.putInt("base_ticks", 20);
		work.putBoolean("myriad", false);
		work.put("recipe", snapshot);
		return work;
	}
}
