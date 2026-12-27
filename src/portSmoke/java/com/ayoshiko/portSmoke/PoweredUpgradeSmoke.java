package com.ayoshiko.portSmoke;

import appeng.api.config.Actionable;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.CraftingSubmitErrorCode;
import appeng.api.networking.crafting.ICraftingCPU;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.storage.MEStorage;
import appeng.blockentity.crafting.MolecularAssemblerBlockEntity;
import appeng.blockentity.crafting.PatternProviderBlockEntity;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.mixin.accessor.BasicInventorySlotAccessor;
import com.ayoshiko.productivebeesgenesis.recipe.ApiaryShapedRecipe;
import com.google.gson.JsonArray;
import cy.jdkdigital.productivebees.init.ModFluids;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraftforge.fluids.FluidStack;

import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** One exact crafting pattern, first without the loaded machine, then with it. */
final class PoweredUpgradeSmoke {
	private enum Phase { WAIT_PATTERN, MISSING_INPUT, FULL_INPUT, ASSEMBLING, DONE }

	private final ServerLevel level;
	private final JsonArray checks;
	private final MolecularAssemblerBlockEntity assembler;
	private final IActionSource source;
	private final Map<AEItemKey, Long> materials = new LinkedHashMap<>();
	private final AEItemKey empty = AEItemKey.of(ModBlocks.MEK_CENTRIFUGE.get());
	private final AEItemKey filled;
	private final AEItemKey output;
	private Phase phase = Phase.WAIT_PATTERN;
	private Future<ICraftingPlan> calculation;
	private ICraftingCPU cpu;
	private boolean sawAssembler;

	PoweredUpgradeSmoke(ServerLevel level, PatternProviderBlockEntity provider,
			MolecularAssemblerBlockEntity assembler, JsonArray checks) {
		this.level = level;
		this.checks = checks;
		this.assembler = assembler;
		source = IActionSource.ofMachine(provider);
		var id = ResourceLocation.parse("productivebeesgenesis:factory/basic/mek_centrifuge");
		var recipe = (ApiaryShapedRecipe) level.getRecipeManager().byKey(id).orElseThrow();
		var inputs = NonNullList.withSize(9, ItemStack.EMPTY);
		for (int i = 0; i < inputs.size(); i++) {
			var ingredient = recipe.getIngredients().get(i).getItems()[0].copyWithCount(1);
			inputs.set(i, ingredient);
			if (i != 4) materials.merge(AEItemKey.of(ingredient), 1L, Long::sum);
		}
		check(empty.matches(inputs.get(4)), "Unexpected central machine for " + id);
		var machine = (TileEntityMekCentrifuge) unpack(inputs.get(4));
		((BasicInventorySlotAccessor) machine.primaryOutputSlot(0)).productivebeesgenesis$setStackUnchecked(cargo());
		machine.fluidOutputTank().setStack(honey());
		machine.saveToItem(inputs.get(4));
		filled = AEItemKey.of(inputs.get(4));
		check(!empty.equals(filled), "Missing machine contents before encoding");
		var expected = recipe.assemble(new TransientCraftingContainer(null, 3, 3, inputs), level.registryAccess());
		check(expected.is(ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get().asItem()), "Wrong machine upgrade preview");
		output = AEItemKey.of(expected);
		var pattern = PatternDetailsHelper.encodeCraftingPattern(recipe, inputs.toArray(ItemStack[]::new), expected, false, false);
		check(provider.getLogic().getPatternInv().insertItem(0, pattern, false).isEmpty(),
				"Pattern provider rejected the encoded loaded centrifuge");
	}

	private static ItemStack cargo() {
		var cargo = new ItemStack(Items.DIAMOND, 512);
		cargo.getOrCreateTag().putString("identity", "ME cargo");
		return cargo;
	}

	private static FluidStack honey() {
		var honey = new FluidStack(ModFluids.HONEY.get(), 307);
		honey.getOrCreateTag().putString("identity", "ME fluid");
		return honey;
	}

	static void verifyPayload(AEItemKey actual) {
		var stack = ItemStack.of(actual.toStack().save(new CompoundTag()));
		check(stack.is(ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get().asItem()), "Wrong machine returned by the CPU");
		var upgraded = unpack(stack);
		var contents = upgraded.getInventorySlots(null).stream().filter(slot -> !slot.isEmpty()).toList();
		var tanks = upgraded.getFluidTanks(null).stream().filter(tank -> !tank.isEmpty()).toList();
		check(contents.size() == 1 && ItemStack.matches(contents.get(0).getStack(), cargo())
				&& tanks.size() == 1 && honey().isFluidStackIdentical(tanks.get(0).getFluid()),
				"CPU result did not preserve the extended cargo stack and tagged honey");
	}

	private static TileEntityMekanism unpack(ItemStack stack) {
		var block = ((BlockItem) stack.getItem()).getBlock();
		var machine = (TileEntityMekanism) ((EntityBlock) block).newBlockEntity(BlockPos.ZERO, block.defaultBlockState());
		var tag = stack.getTagElement("BlockEntityTag");
		if (tag != null) machine.load(tag.copy());
		return machine;
	}

	boolean tick(IGrid grid, MEStorage cell) {
		var crafting = grid.getCraftingService();
		var storage = grid.getStorageService().getInventory();
		switch (phase) {
			case WAIT_PATTERN -> {
				if (!crafting.isCraftable(output) || crafting.getCpus().isEmpty()) return false;
				check(crafting.getCpus().size() == 1, "Unexpected CPU count");
				cpu = crafting.getCpus().iterator().next();
				check(!cpu.isBusy(), "The isolated CPU already has a job");
				materials.forEach((key, amount) -> insert(storage, key, amount));
				insert(storage, empty, 1);
				calculation = crafting.beginCraftingCalculation(level, () -> source, output, 1,
						CalculationStrategy.REPORT_MISSING_ITEMS);
				phase = Phase.MISSING_INPUT;
			}
			case MISSING_INPUT -> {
				if (!calculation.isDone()) return false;
				var plan = finishedPlan(calculation);
				check(plan.simulation() && plan.missingItems().get(filled) == 1,
						"AE2 substituted an empty machine for the loaded input");
				var rejected = crafting.submitJob(plan, null, cpu, false, source);
				check(rejected.errorCode() == CraftingSubmitErrorCode.INCOMPLETE_PLAN && !cpu.isBusy()
						&& count(cell, empty) == 1 && count(cell, output) == 0, "Incomplete plan started work");
				materials.forEach((key, amount) -> check(count(cell, key) == amount, "Rejected plan spent " + key));
				checks.add("AE2 rejects a missing NBT-specific machine without consuming the empty substitute or materials");
				insert(storage, filled, 1);
				calculation = crafting.beginCraftingCalculation(level, () -> source, output, 1,
						CalculationStrategy.REPORT_MISSING_ITEMS);
				phase = Phase.FULL_INPUT;
			}
			case FULL_INPUT -> {
				if (!calculation.isDone()) return false;
				var plan = finishedPlan(calculation);
				check(!plan.simulation() && plan.usedItems().get(filled) == 1 && plan.usedItems().get(empty) == 0
						&& plan.finalOutput().equals(new GenericStack(output, 1)), "Wrong loaded-machine plan");
				// Standalone jobs route to storage. AE2 15 returns no requester link for them.
				var submitted = crafting.submitJob(plan, null, cpu, false, source);
				check(submitted.successful() && cpu.isBusy(), "CPU submission failed: " + submitted.errorCode());
				phase = Phase.ASSEMBLING;
			}
			case ASSEMBLING -> {
				sawAssembler |= assembler.getCurrentPattern() != null && assembler.getCraftingProgress() > 0;
				if (cpu.isBusy() || count(cell, output) == 0) return false;
				check(sawAssembler, "No active molecular assembler observed for the CPU job");
				verifyStock(cell);
				var actual = cell.getAvailableStacks().keySet().stream().filter(output::equals)
						.map(AEItemKey.class::cast).findFirst().orElseThrow();
				verifyPayload(actual);
				checks.add("Powered AE2 CPU and molecular assembler upgraded one centrifuge with 512 tagged items and 307 mB tagged honey");
				phase = Phase.DONE;
			}
			case DONE -> verifyStock(cell);
		}
		return phase == Phase.DONE;
	}

	static ICraftingPlan finishedPlan(Future<ICraftingPlan> calculation) {
		try {
			// Only called after isDone(). Keep the server free to advance AE2's calculation queue.
			return calculation.get();
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new AssertionError("Interrupted while obtaining a completed plan", interrupted);
		} catch (ExecutionException failure) {
			throw new AssertionError("AE2 calculation failed", failure.getCause());
		}
	}

	private void insert(MEStorage storage, AEItemKey key, long amount) {
		check(storage.insert(key, amount, Actionable.MODULATE, source) == amount, "ME drive rejected " + key);
	}

	private long count(MEStorage storage, AEItemKey key) {
		return storage.extract(key, Long.MAX_VALUE, Actionable.SIMULATE, source);
	}

	private void verifyStock(MEStorage cell) {
		check(count(cell, filled) == 0 && count(cell, empty) == 1 && count(cell, output) == 1 && !cpu.isBusy(),
				"Missing, substituted or duplicated machine after automatic crafting");
		materials.forEach((key, amount) -> check(count(cell, key) == 0, "Unconsumed upgrade material " + key));
	}

	String state() {
		return phase + ", busy=" + (cpu != null && cpu.isBusy()) + ", assembler=" + sawAssembler;
	}
}
