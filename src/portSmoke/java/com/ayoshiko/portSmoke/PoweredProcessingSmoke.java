package com.ayoshiko.portSmoke;

import appeng.api.config.Actionable;
import appeng.api.config.Settings;
import appeng.api.config.YesNo;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingCPU;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.storage.MEStorage;
import appeng.blockentity.crafting.PatternProviderBlockEntity;
import appeng.helpers.patternprovider.PatternProviderTarget;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import java.util.Set;
import java.util.concurrent.Future;
import mekanism.api.RelativeSide;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.tile.component.config.ConfigInfo;
import mekanism.common.tile.component.config.DataType;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Items;

import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** Verify the provider's side checks and blocking mode against the live centrifuge inventory. */
final class PoweredProcessingSmoke {
	private enum Phase { WAIT_PATTERN, PLANNING, CLOSED, PROCESSING, COMPLETE }

	private final ServerLevel level;
	private final TileEntityMekCentrifuge machine;
	private final IActionSource source;
	private final AEItemKey raw = AEItemKey.of(Items.COBBLESTONE);
	private final AEItemKey cooked = AEItemKey.of(Items.STONE);
	private final ConfigInfo sides;
	private final PatternProviderTarget target;
	private Future<ICraftingPlan> calculation;
	private ICraftingCPU cpu;
	private Phase phase = Phase.WAIT_PATTERN;
	private int blockedTicks;
	private boolean sawInput;

	PoweredProcessingSmoke(ServerLevel level, PatternProviderBlockEntity provider, TileEntityMekCentrifuge machine) {
		this.level = level;
		this.machine = machine;
		source = IActionSource.ofMachine(provider);
		check(machine.getBlockPos().above().equals(provider.getBlockPos()), "Provider must face the top input");
		machine.productivebeesgenesis$setAeItemInputEnabled(false);
		machine.productivebeesgenesis$getAe2StateHolder().setSmeltingCompatEnabled(true);
		machine.productivebeesgenesis$onSmeltingCompatChanged();
		check(machine.containsRecipe(raw.toStack()), "Missing cobblestone smelting recipe");
		sides = machine.getConfig().getConfig(TransmissionType.ITEM);
		sides.setDataType(DataType.NONE, RelativeSide.TOP);
		target = PatternProviderTarget.get(level, machine.getBlockPos(), machine, Direction.UP, source);
		check(target != null && target.insert(raw, 1, Actionable.SIMULATE) == 0, "Closed ME side accepted work");
		var pattern = PatternDetailsHelper.encodeProcessingPattern(new GenericStack[]{new GenericStack(raw, 1)},
				new GenericStack[]{new GenericStack(cooked, 1)});
		provider.getLogic().getConfigManager().putSetting(Settings.BLOCKING_MODE, YesNo.YES);
		check(provider.getLogic().isBlocking() && provider.getLogic().getPatternInv().insertItem(1, pattern, false).isEmpty(),
				"Failed to install blocking processing pattern");
	}

	boolean tick(IGrid grid, MEStorage cell) {
		var crafting = grid.getCraftingService();
		var storage = grid.getStorageService().getInventory();
		switch (phase) {
			case WAIT_PATTERN -> {
				if (!crafting.isCraftable(cooked)) return false;
				cpu = crafting.getCpus().iterator().next();
				check(!cpu.isBusy() && storage.insert(raw, 2, Actionable.MODULATE, source) == 2,
						"Unable to stock the processing job");
				calculation = crafting.beginCraftingCalculation(level, () -> source, cooked, 2,
						CalculationStrategy.REPORT_MISSING_ITEMS);
				phase = Phase.PLANNING;
			}
			case PLANNING -> {
				if (!calculation.isDone()) return false;
				var plan = PoweredUpgradeSmoke.finishedPlan(calculation);
				check(!plan.simulation() && plan.usedItems().get(raw) == 2 && plan.finalOutput().equals(new GenericStack(cooked, 2)),
						"Invalid processing plan");
				var submitted = crafting.submitJob(plan, null, cpu, false, source);
				check(submitted.successful() && cpu.isBusy(), "Processing submission failed: " + submitted.errorCode());
				phase = Phase.CLOSED;
			}
			case CLOSED -> {
				check(cpu.isBusy() && machine.inputSlot(0).isEmpty() && cell.extract(cooked, 1, Actionable.SIMULATE, source) == 0,
						"Provider delivered processing inputs through a closed face");
				if (++blockedTicks < 20) return false;
				sides.setDataType(DataType.INPUT, RelativeSide.TOP);
				check(target.insert(raw, 1, Actionable.SIMULATE) == 1 && machine.inputSlot(0).isEmpty(),
						"Reopened provider target lost capacity or mutated the input during simulation");
				phase = Phase.PROCESSING;
			}
			case PROCESSING -> {
				var input = machine.inputSlot(0).getStack();
				if (!input.isEmpty()) {
					check(raw.matches(input) && input.getCount() == 1 && target.containsPatternInput(Set.of(raw)),
							"Blocking provider failed to see the buffered input or dispatched a second one");
					sawInput = true;
				}
				if (cpu.isBusy() || cell.extract(cooked, 2, Actionable.SIMULATE, source) < 2) return false;
				check(sawInput, "Processing job bypassed the centrifuge");
				phase = Phase.COMPLETE;
			}
			case COMPLETE -> { }
		}
		if (phase != Phase.COMPLETE) return false;
		check(cell.extract(cooked, 3, Actionable.SIMULATE, source) == 2 && cell.extract(raw, 1, Actionable.SIMULATE, source) == 0
				&& machine.inputSlot(0).isEmpty() && machine.primaryOutputSlot(0).isEmpty() && !cpu.isBusy(),
				"Unexpected balance after processing two items");
		return true;
	}

	String state() {
		return phase + ", blocked=" + blockedTicks + ", sawInput=" + sawInput + ", job=" + (cpu == null ? null : cpu.getJobStatus());
	}
}
