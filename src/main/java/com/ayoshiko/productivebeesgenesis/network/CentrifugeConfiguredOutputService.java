package com.ayoshiko.productivebeesgenesis.network;

import com.ayoshiko.productivebeesgenesis.logistics.ItemPushHelper;
import com.ayoshiko.productivebeesgenesis.logistics.LoadedBlockEntities;
import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mixin.accessor.BasicInventorySlotAccessor;
import com.ayoshiko.productivebeesgenesis.util.LogThrottle;
import mekanism.api.Action;
import mekanism.api.RelativeSide;
import mekanism.api.inventory.IInventorySlot;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.tile.component.config.ConfigInfo;
import mekanism.common.tile.component.config.DataType;
import mekanism.common.tile.interfaces.ISideConfiguration;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** 按 Mekanism 物品侧面配置，将离心机输入物品转移到相邻容器。 */
final class CentrifugeConfiguredOutputService {

	private CentrifugeConfiguredOutputService() {
	}

	static Result transfer(Level level, BlockEntity blockEntity, List<IInventorySlot> inputSlots) {
		if (!(blockEntity instanceof ISideConfiguration sideConfiguration)) {
			return new Result(0L, 0, 0);
		}
		BlockPos sourcePos = blockEntity.getBlockPos();
		Targets targets = findTargets(level, sourcePos, sideConfiguration);
		if (targets.handlers().isEmpty()) {
			return new Result(0L, targets.configuredOutputSides(), targets.handlers().size());
		}

		OutputCustody custody = OutputCustody.of(blockEntity);
		long transferred = 0L;
		for (IInventorySlot source : inputSlots) {
			if (source == null || source.isEmpty()) continue;
			for (Target target : targets.handlers()) {
				if (source.isEmpty() || blockEntity.isRemoved() || custody.externalOutputBlocked()) break;
				transferred += transferToTarget(source, target.handler(), custody,
						level.dimension().location() + ":" + sourcePos + ":input-return", target);
			}
		}
		return new Result(transferred, targets.configuredOutputSides(), targets.handlers().size());
	}

	private static Targets findTargets(Level level, BlockPos sourcePos,
			ISideConfiguration sideConfiguration) {
		ConfigInfo itemConfig = sideConfiguration.getConfig().getConfig(TransmissionType.ITEM);
		if (itemConfig == null) return new Targets(0, List.of());
		Direction facing = sideConfiguration.getDirection();
		int configuredOutputSides = 0;
		List<Target> handlers = new ArrayList<>(Direction.values().length);
		Set<IItemHandler> uniqueHandlers = Collections.newSetFromMap(new IdentityHashMap<>());
		for (Direction worldSide : Direction.values()) {
			RelativeSide relativeSide = RelativeSide.fromDirections(facing, worldSide);
			DataType dataType = itemConfig.getDataType(relativeSide);
			if (!itemConfig.isSideEnabled(relativeSide)
					|| dataType == null || !dataType.canOutput()) continue;
			configuredOutputSides++;
			try {
				BlockEntity neighbor = LoadedBlockEntities.get(level, sourcePos.relative(worldSide));
				if (neighbor == null) continue;
				var capability = neighbor.getCapability(ForgeCapabilities.ITEM_HANDLER, worldSide.getOpposite());
				IItemHandler handler = capability.orElse(null);
				if (handler != null && capability.isPresent() && uniqueHandlers.add(handler)) {
					handlers.add(new Target(handler, capability));
				}
			} catch (LinkageError | RuntimeException e) {
				LogThrottle.warn("centrifuge_input_return_capability",
						"读取离心机物品输出面 {} 的相邻容器失败: {}", worldSide, e.toString());
			}
		}
		return new Targets(configuredOutputSides, List.copyOf(handlers));
	}

	static int transferToTarget(IInventorySlot source, IItemHandler target, OutputCustody custody,
			String destination) {
		return transferToTarget(source, target, custody, destination, () -> true);
	}

	private static int transferToTarget(IInventorySlot source, IItemHandler target, OutputCustody custody,
			String destination, BooleanSupplier valid) {
		if (!valid.getAsBoolean() || custody.externalOutputBlocked()) return 0;
		ItemStack sourceSnapshot = source.getStack().copy();
		int requested = sourceSnapshot.getCount();
		if (requested <= 0) return 0;
		int accepted;
		try {
			accepted = ItemPushHelper.simulateInsert(target, sourceSnapshot.copy(), valid);
			if (accepted <= 0 || accepted > requested || !valid.getAsBoolean()) return 0;
			int available = source.shrinkStack(accepted, Action.SIMULATE);
			if (available <= 0 || available > accepted || !valid.getAsBoolean() || custody.externalOutputBlocked()
					|| !ItemStack.matches(sourceSnapshot, source.getStack())) return 0;
			accepted = available;
		} catch (LinkageError | RuntimeException e) {
			LogThrottle.warn("centrifuge_input_return_local_simulate",
					"模拟向离心机相邻容器输出物品失败: {}", e.toString());
			return 0;
		}
		// 已关闭熔炼兼容时，当前物品可能不再通过槽位插入校验。按原生回执扣量，逐槽交接。
		int taken = source.shrinkStack(accepted, Action.EXECUTE);
		if (taken <= 0) return 0;
		ItemStack extracted = sourceSnapshot.copyWithCount(taken);
		ItemStack remainder = ItemPushHelper.insert(target, extracted, custody, destination, valid);
		int handed = taken - remainder.getCount();
		// 只有发生未知回执的那次提交留在记录中，之前已完成的槽仍按实际接收量报告。
		if (custody.externalOutputBlocked() && !custody.failure().isEmpty()) {
			return (int) Math.max(0, handed - custody.amount());
		}
		if (!remainder.isEmpty()) {
			// 只返还明确未被接收的数量；未知结果由 custody 持有，绝不回填整份快照。
			custody.retainItem(remainder, destination + ":known-remainder");
			custody.recoverItem(stack -> {
				ItemStack current = source.getStack();
				if (!current.isEmpty() && !ItemStack.isSameItemSameTags(current, stack)) return 0;
				int space = Math.max(0, source.getLimit(stack) - current.getCount());
				int restored = Math.min(space, stack.getCount());
				if (restored > 0) {
					var restoredStack = stack.copyWithCount(current.getCount() + restored);
					// 仅回填原槽取出的同一物品，不让配方变更导致原料无法归还。
					if (source instanceof BasicInventorySlotAccessor slot) {
						slot.productivebeesgenesis$setStackUnchecked(restoredStack);
					} else source.setStack(restoredStack);
				}
				return restored;
			});
		}
		return handed;
	}

	record Result(long transferred, int configuredOutputSides, int targetContainers) {
	}

	private record Target(IItemHandler handler, LazyOptional<IItemHandler> capability) implements BooleanSupplier {
		@Override public boolean getAsBoolean() { return capability.isPresent(); }
	}

	private record Targets(int configuredOutputSides, List<Target> handlers) {
	}

}
