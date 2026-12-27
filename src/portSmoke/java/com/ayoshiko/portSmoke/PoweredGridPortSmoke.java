package com.ayoshiko.portSmoke;

import appeng.api.config.Actionable;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.IGrid;
import appeng.api.networking.IManagedGridNode;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.storage.MEStorage;
import appeng.api.storage.StorageCells;
import appeng.blockentity.crafting.CraftingBlockEntity;
import appeng.blockentity.crafting.MolecularAssemblerBlockEntity;
import appeng.blockentity.crafting.PatternProviderBlockEntity;
import appeng.blockentity.networking.EnergyCellBlockEntity;
import appeng.blockentity.storage.DriveBlockEntity;
import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEItems;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2GridNodeManager;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2InputFilter;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2ItemFingerprint;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import cy.jdkdigital.productivebees.common.recipe.CentrifugeRecipe;
import cy.jdkdigital.productivebees.init.ModFluids;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;

import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** Runs beside the PB ticker checks, inside the same isolated forced chunk. */
final class PoweredGridPortSmoke implements BooleanSupplier {
	private static final TagKey<net.minecraft.world.item.Item> WAX = TagKey.create(Registries.ITEM, ResourceLocation.parse("forge:wax"));

	private enum Phase { UNPOWERED, BOOT, INPUT, PROCESSING, ITEM_OUTPUT, FLUID_OUTPUT, SETTLED, PROCESS_PATTERN }

	private final ServerLevel level;
	private final JsonArray checks;
	private final JsonObject report;
	private final EnergyCellBlockEntity energy;
	private final DriveBlockEntity drive;
	private final CraftingBlockEntity cpu;
	private final PatternProviderBlockEntity provider;
	private final MolecularAssemblerBlockEntity assembler;
	private final TileEntityMekCentrifuge machine;
	private final AEItemKey comb;
	private final AEItemKey variant;
	private final AEFluidKey honey = AEFluidKey.of(ModFluids.HONEY.get());
	private final Map<AEItemKey, Long> products = new LinkedHashMap<>();
	private final IActionSource source;
	private Phase phase = Phase.UNPOWERED;
	private PoweredUpgradeSmoke upgrade;
	private PoweredProcessingSmoke processing;
	private int ticks;
	private int stable;

	static BooleanSupplier start(ServerLevel level, BlockPos origin, JsonArray checks, JsonObject report) {
		return new PoweredGridPortSmoke(level, origin, checks, report);
	}

	private static ItemStack ironComb(ServerLevel level) {
		var recipe = (CentrifugeRecipe) level.getRecipeManager().byKey(
				ResourceLocation.parse("productivebees:centrifuge/raw_materials/honeycomb_iron")).orElseThrow();
		return recipe.ingredient.getItems()[0].copy();
	}

	private static AEItemKey namedComb(ItemStack iron) {
		return AEItemKey.of(iron.copy().setHoverName(Component.literal("Keep in drive")));
	}

	static void verifySaved(ServerLevel level, BlockPos pos, JsonArray checks) {
		var machine = (TileEntityMekCentrifuge) level.getBlockEntity(pos.west().below());
		var drive = (DriveBlockEntity) level.getBlockEntity(pos.east());
		var provider = (PatternProviderBlockEntity) level.getBlockEntity(pos.west());
		check(machine != null && drive != null && provider != null, "Missing saved AE2 devices");
		var holder = machine.productivebeesgenesis$getAe2StateHolder();
		var filter = machine.productivebeesgenesis$getAeInputFilter();
		var iron = ironComb(level);
		var normal = AEItemKey.of(iron);
		check(!holder.isAeItemInputEnabled() && holder.isAeItemOutputEnabled() && holder.isAeFluidOutputEnabled()
				&& holder.isSmeltingCompatEnabled() && !holder.isCentrifugeDirectAeOutputEnabled()
				&& !holder.isAeInputNbtIgnore(), "AE2 machine settings changed after reload");
		check(filter.getFilterMode() == Ae2InputFilter.FilterMode.WHITELIST && filter.isPreciseMode()
				&& filter.isDirectNetworkStockAt(0) && filter.getDirectReserveAmountAt(0) == 1
				&& filter.getDirectAmountAt(0) == 4 && filter.getNonEmptyEntries().size() == 1
				&& normal.equals(Ae2ItemFingerprint.decode(filter.getEntryAt(0).directFingerprint, level.registryAccess())),
				"AE2 exact filter or stock settings changed after reload");
		// On a fresh chunk load the drive's transient watchers may not have received onReady yet.
		var slots = drive.getInternalInventory();
		var itemCell = StorageCells.getCellInventory(slots.getStackInSlot(0).copy(), null);
		var fluidCell = StorageCells.getCellInventory(slots.getStackInSlot(1).copy(), null);
		check(itemCell != null && fluidCell != null, "Missing saved AE2 storage cells");
		var items = itemCell.getAvailableStacks();
		var fluids = fluidCell.getAvailableStacks();
		var patterns = provider.getLogic().getPatternInv();
		var crafting = PatternDetailsHelper.decodePattern(patterns.getStackInSlot(0).copy(), level);
		var processing = PatternDetailsHelper.decodePattern(patterns.getStackInSlot(1).copy(), level);
		check(provider.getLogic().isBlocking() && crafting != null && processing != null
				&& crafting.getPrimaryOutput().amount() == 1
				&& processing.getPrimaryOutput().equals(new GenericStack(AEItemKey.of(Items.STONE), 1)),
				"Missing saved crafting or processing pattern");
		var upgraded = (AEItemKey) crafting.getPrimaryOutput().what();
		long ironCount = items.get(AEItemKey.of(Items.RAW_IRON));
		check(items.get(normal) == 1 && items.get(namedComb(iron)) == 3 && items.get(upgraded) == 1
				&& items.get(AEItemKey.of(ModBlocks.MEK_CENTRIFUGE.get())) == 1 && items.get(AEItemKey.of(Items.STONE)) == 2
				&& items.keySet().stream().filter(key -> key.isTagged(WAX)).mapToLong(items::get).sum() == 1
				&& (ironCount == 0 || ironCount == 1) && items.size() == 6 + ironCount && fluids.size() == 1
				&& fluids.get(AEFluidKey.of(ModFluids.HONEY.get())) == 50, "Wrong items or fluids in saved AE2 cells");
		PoweredUpgradeSmoke.verifyPayload(upgraded);
		checks.add("Saved AE2 cells, exact filters, settings, both patterns and upgraded machine cargo survived disk reload");
	}

	private PoweredGridPortSmoke(ServerLevel level, BlockPos pos, JsonArray checks, JsonObject report) {
		this.level = level;
		this.checks = checks;
		this.report = report;
		energy = place(pos, AEBlocks.DENSE_ENERGY_CELL.block(), EnergyCellBlockEntity.class);
		drive = place(pos.east(), AEBlocks.DRIVE.block(), DriveBlockEntity.class);
		cpu = place(pos.south(), AEBlocks.CRAFTING_STORAGE_64K.block(), CraftingBlockEntity.class);
		provider = place(pos.west(), AEBlocks.PATTERN_PROVIDER.block(), PatternProviderBlockEntity.class);
		assembler = place(pos.west(2), AEBlocks.MOLECULAR_ASSEMBLER.block(), MolecularAssemblerBlockEntity.class);
		machine = place(pos.west().below(), ModBlocks.MEK_CENTRIFUGE.get(), TileEntityMekCentrifuge.class);
		source = IActionSource.ofMachine(drive);
		var iron = ironComb(level);
		comb = AEItemKey.of(iron);
		variant = namedComb(iron);
		check(!comb.equals(variant) && machine.containsRecipe(iron), "Invalid AE2 comb fixture");
		machine.productivebeesgenesis$getAe2StateHolder().setSmeltingCompatEnabled(false);
		machine.productivebeesgenesis$getAe2StateHolder().setCentrifugeDirectAeOutputEnabled(false);
		machine.productivebeesgenesis$setAeItemInputEnabled(false);
		machine.productivebeesgenesis$setAeItemOutputEnabled(false);
		machine.productivebeesgenesis$setAeFluidOutputEnabled(false);
		machine.productivebeesgenesis$setAeInputNbtIgnore(false);
		var filter = machine.productivebeesgenesis$getAeInputFilter();
		filter.setFilterMode(Ae2InputFilter.FilterMode.WHITELIST);
		filter.setPreciseMode(true);
		filter.setDirectEntryFingerprintAt(0, Ae2ItemFingerprint.encode(comb, level.registryAccess()));
		if (!filter.isDirectNetworkStockAt(0)) filter.toggleDirectNetworkStockAt(0);
		filter.setDirectReserveAmountAt(0, 1);
		filter.setDirectAmountAt(0, 4);
	}

	private <T> T place(BlockPos pos, Block block, Class<T> type) {
		check(level.isEmptyBlock(pos) && level.setBlockAndUpdate(pos, block.defaultBlockState()),
				"Could not place " + block + " at " + pos);
		return type.cast(level.getBlockEntity(pos));
	}

	@Override
	public boolean getAsBoolean() {
		if (++ticks > 1_600) throw new AssertionError("Powered AE2 grid timed out: " + state());
		if (phase == Phase.UNPOWERED) {
			if (ticks < 12) return false;
			check(!energy.getMainNode().isPowered() && machine.energyContainer().getEnergy().isZero(),
					"Disconnected centrifuge or grid acquired unexpected power");
			var slots = drive.getInternalInventory();
			check(slots.insertItem(0, AEItems.ITEM_CELL_4K.stack(), false).isEmpty()
					&& slots.insertItem(1, AEItems.FLUID_CELL_4K.stack(), false).isEmpty(), "Drive rejected its cells");
			check(energy.injectAEPower(energy.getAEMaxPower(), Actionable.MODULATE) == 0,
					"Empty dense cell did not accept a full charge");
			phase = Phase.BOOT;
			return false;
		}
		var grid = energy.getMainNode().getGrid();
		if (!online(grid)) {
			if (phase != Phase.BOOT || ticks >= 240) throw new AssertionError("Disconnected AE2 grid: " + state());
			return false;
		}
		if (phase == Phase.BOOT) {
			if (machine.energyContainer().getEnergy().isZero()) return false;
			check(energy.getAECurrentPower() < energy.getAEMaxPower(), "Dense cell was not debited");
			report.addProperty("poweredGridOnlineTicks", ticks);
			checks.add("AE2 drive, crafting CPU, provider, assembler and centrifuge booted on one grid drawing native AE power");
			upgrade = new PoweredUpgradeSmoke(level, provider, assembler, checks);
			var storage = grid.getStorageService().getInventory();
			check(storage.insert(variant, 3, Actionable.MODULATE, source) == 3
					&& storage.insert(comb, 2, Actionable.MODULATE, source) == 2, "ME drive refused iron combs");
			machine.productivebeesgenesis$toggleAeItemInput();
			phase = Phase.INPUT;
		}
		var items = drive.getCellInventory(0);
		var fluids = drive.getCellInventory(1);
		if (phase == Phase.PROCESS_PATTERN) {
			if (!processing.tick(grid, items)) return false;
			check(upgrade.tick(grid, items) && count(items, comb) == 1 && count(items, variant) == 3
					&& count(fluids, honey) == 50 && machine.fluidOutputTank().isEmpty() && itemsDrained(),
					"Processing changed the previously settled stocks");
			products.forEach((key, amount) -> check(count(items, key) == amount, "Processing affected " + key));
			checks.add("AE2 blocking provider respected the closed top, sent one cobblestone at a time and returned two stone via the centrifuge");
			report.addProperty("poweredGridProcessingTicks", ticks);
			return true;
		}
		boolean crafted = upgrade.tick(grid, items);
		if (crafted && !report.has("poweredGridCraftedTicks")) report.addProperty("poweredGridCraftedTicks", ticks);
		check(count(items, variant) == 3, "Exact whitelist pulled a different NBT variant");
		if (phase == Phase.INPUT) {
			if (machine.inputSlot(0).isEmpty()) return false;
			var input = machine.inputSlot(0).getStack();
			check(comb.matches(input) && input.getCount() == 1,
					"Incorrect AE2 input: " + input + " " + input.getTag() + ", ordinary stock=" + count(items, comb));
			checks.add("Powered centrifuge pulled one iron comb under a precise whitelist, retaining the stock floor and named variant");
			phase = Phase.PROCESSING;
		}
		check(count(items, comb) == 1, "AE2 input violated the one-comb stock floor");
		if (phase == Phase.PROCESSING) {
			if (machine.fluidOutputTank().isEmpty()) return false;
			check(machine.inputSlot(0).isEmpty() && machine.fluidOutputTank().getFluidAmount() == 50
					&& count(fluids, honey) == 0, "Closed output lost or transferred PB honey");
			for (var slot : List.of(machine.primaryOutputSlot(0), machine.secondaryOutputSlot(0), machine.tertiaryOutputSlot(0))) {
				if (!slot.isEmpty()) products.merge(AEItemKey.of(slot.getStack()), (long) slot.getCount(), Long::sum);
			}
			check(products.entrySet().stream().filter(e -> e.getKey().isTagged(WAX)).mapToLong(Map.Entry::getValue).sum() == 1,
					"PB iron comb did not produce one guaranteed wax: " + products);
			products.forEach((key, value) -> check(count(items, key) == 0, "Closed output leaked " + key));
			machine.toggleAeItemOutput();
			phase = Phase.ITEM_OUTPUT;
			return false;
		}
		if (phase == Phase.ITEM_OUTPUT) {
			check(count(fluids, honey) == 0 && machine.fluidOutputTank().getFluidAmount() == 50,
					"Item ejection also drained disabled fluid output");
			if (!itemsDrained()) return false;
			machine.toggleAeFluidOutput();
			phase = Phase.FLUID_OUTPUT;
		}
		check(itemsDrained(), "Items reappeared locally after AE2 delivery");
		products.forEach((key, amount) -> check(count(items, key) == amount, "Wrong ME item balance for " + key));
		if (!machine.fluidOutputTank().isEmpty()) return false;
		check(count(fluids, honey) == 50 && machine.inputSlot(0).isEmpty(), "Missing or duplicated ME honey");
		phase = Phase.SETTLED;
		if (!crafted || ++stable < 40) return false;
		checks.add("Independent AE2 output toggles delivered the exact PB items and 50 mB honey into separate physical storage cells once");
		report.addProperty("poweredGridSettledTicks", ticks);
		processing = new PoweredProcessingSmoke(level, provider, machine);
		phase = Phase.PROCESS_PATTERN;
		return false;
	}

	private boolean online(IGrid grid) {
		if (grid == null || !grid.getEnergyService().isNetworkPowered() || !cpu.isFormed()) return false;
		if (!(machine.productivebeesgenesis$getAe2GridNode() instanceof IManagedGridNode node)) return false;
		return List.of(node, drive.getMainNode(), cpu.getMainNode(), provider.getMainNode(), assembler.getMainNode())
				.stream().allMatch(n -> n.getGrid() == grid && n.isActive());
	}

	private long count(MEStorage cell, AEKey key) {
		return cell.extract(key, Long.MAX_VALUE, Actionable.SIMULATE, source);
	}

	private boolean itemsDrained() {
		return machine.primaryOutputSlot(0).isEmpty() && machine.secondaryOutputSlot(0).isEmpty()
				&& machine.tertiaryOutputSlot(0).isEmpty();
	}

	private String state() {
		var grid = energy.getMainNode().getGrid();
		return phase + ", charge=" + energy.getAECurrentPower() + ", size=" + (grid != null ? grid.size() : 0)
				+ ", drive=" + drive.getMainNode().isActive() + ", cpu=" + cpu.isFormed() + "/" + cpu.getMainNode().isActive()
				+ ", provider=" + provider.getMainNode().isActive() + ", assembler=" + assembler.getMainNode().isActive()
				+ ", machine=" + Ae2GridNodeManager.getGridNodeState(machine) + ", energy=" + machine.energyContainer().getEnergy()
				+ ", input=" + machine.inputSlot(0).getStack() + ", honey=" + machine.fluidOutputTank().getFluidAmount()
				+ ", crafting=" + (upgrade == null ? "not started" : upgrade.state())
				+ ", processing=" + (processing == null ? "not started" : processing.state());
	}
}
