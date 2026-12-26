package com.ayoshiko.productivebeesgenesis.mek.ae2;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.MEStorage;
import com.ayoshiko.productivebeesgenesis.inventory.OutputFluidTank;
import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.IFactoryPbDelegateAccess;
import com.ayoshiko.productivebeesgenesis.mek.IMekCentrifugeTile;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeProcessor;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.mixin.accessor.BasicInventorySlotAccessor;
import com.ayoshiko.productivebeesgenesis.util.LogThrottle;
import com.ayoshiko.productivebeesgenesis.util.SaturatingMath;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import mekanism.api.RelativeSide;
import mekanism.api.inventory.IInventorySlot;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.tile.component.TileComponentConfig;
import mekanism.common.tile.component.config.ConfigInfo;
import mekanism.common.tile.component.config.DataType;
import mekanism.common.tile.component.config.slot.ISlotInfo;
import mekanism.common.tile.interfaces.ISideConfiguration;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fluids.FluidStack;

import java.util.Set;

/**
 * Native AE2 storage view used by adjacent interfaces for centrifuge item and fluid IO.
 * It avoids rebuilding generic capability facades and shares snapshots across all queried sides.
 */
final class CentrifugeExternalAeStorage implements MEStorage {

	private static final Component DESCRIPTION = Component.translatable(
			"block.productivebeesgenesis.mek_centrifuge");

	private final SharedState shared;
	private final Direction side;

	private CentrifugeExternalAeStorage(SharedState shared, Direction side) {
		this.shared = shared;
		this.side = side;
	}

	static MEStorage getOrCreate(IAe2OutputHostBase host, IMekCentrifugeTile centrifuge,
			ISideConfiguration sideConfiguration, Direction side) {
		Ae2OutputStateHolder holder = host.productivebeesgenesis$getAe2StateHolder();
		Object cached = holder.getCentrifugeExternalStorageCache();
		Cache cache = cached instanceof Cache existing ? existing : null;
		if (cache == null) {
			synchronized (holder) {
				cached = holder.getCentrifugeExternalStorageCache();
				cache = cached instanceof Cache existing ? existing : null;
				if (cache == null) {
					cache = new Cache(new SharedState(host, centrifuge, sideConfiguration));
					holder.setCentrifugeExternalStorageCache(cache);
				}
			}
		}
		int index = side.ordinal();
		CentrifugeExternalAeStorage storage = cache.bySide[index];
		if (storage == null) {
			synchronized (cache) {
				storage = cache.bySide[index];
				if (storage == null) {
					storage = new CentrifugeExternalAeStorage(cache.shared, side);
					cache.bySide[index] = storage;
				}
			}
		}
		return storage;
	}

	@Override
	public long insert(AEKey what, long amount, Actionable mode, IActionSource source) {
		MEStorage.checkPreconditions(what, amount, mode, source);
		if (!(what instanceof AEItemKey itemKey)
				|| !allows(TransmissionType.ITEM, false)) {
			return 0L;
		}
		ItemStack probe = itemKey.toStack();
		if (probe.isEmpty() || !shared.centrifuge.productivebeesgenesis$isValidInput(probe)) {
			return 0L;
		}

		int slotCount = shared.centrifuge.productivebeesgenesis$getInputSlotCount();
		if (slotCount <= 0) return 0L;
		int start = Math.floorMod(shared.inputCursor, slotCount);
		Action action = mode.isSimulate() ? Action.SIMULATE : Action.EXECUTE;
		long inserted = 0L;
		int lastUsed = -1;
		for (int offset = 0; offset < slotCount && inserted < amount; offset++) {
			int index = (start + offset) % slotCount;
			IInventorySlot slot = shared.centrifuge.productivebeesgenesis$getInputSlot(index);
			if (slot == null) continue;
			int offeredCount = SaturatingMath.saturatingToInt(amount - inserted);
			if (offeredCount <= 0) break;
			ItemStack offered = itemKey.toStack(offeredCount);
			ItemStack remainder = slot.insertItem(offered, action, AutomationType.EXTERNAL);
			int remainderCount = remainder.isEmpty() ? 0 : Math.min(offeredCount, remainder.getCount());
			int insertedNow = offeredCount - remainderCount;
			if (insertedNow > 0) {
				inserted = SaturatingMath.saturatingAdd(inserted, insertedNow);
				lastUsed = index;
			}
		}
		if (!mode.isSimulate() && inserted > 0 && lastUsed >= 0) {
			shared.inputCursor = (lastUsed + 1) % slotCount;
			// 外部样板发配（尤其过载供应器少次大批次）只填游标经过的少数槽；去抖触发 Mekanism 原生
			// 自动均摊把输入摊到所有产线以吃满并行。不改游标（多蜜脾语义保持），去抖保证每刻至多一次排序。
			shared.centrifuge.productivebeesgenesis$markInputSortingNeeded();
		}
		return Math.min(inserted, amount);
	}

	@Override
	public long extract(AEKey what, long amount, Actionable mode, IActionSource source) {
		MEStorage.checkPreconditions(what, amount, mode, source);
		if (what instanceof AEItemKey itemKey && allows(TransmissionType.ITEM, true)) {
			return extractItem(itemKey, amount, mode);
		}
		if (what instanceof AEFluidKey fluidKey && allows(TransmissionType.FLUID, true)) {
			return extractFluid(fluidKey, amount, mode);
		}
		return 0L;
	}

	@Override
	public void getAvailableStacks(KeyCounter out) {
		if (allows(TransmissionType.ITEM, true)) {
			refreshItemSnapshot();
			// 定长数组快照直接逐条写入调用方的计数器：KeyCounter.add 是累加语义，
			// 同一物品出现在多个输出槽时会自动合并，与旧的 addAll 结果一致。
			for (int i = 0; i < shared.itemSnapshotCount; i++) {
				out.add((AEItemKey) shared.itemSnapshotKeys[i], shared.itemSnapshotAmounts[i]);
			}
		}
		if (allows(TransmissionType.FLUID, true)) {
			int tankCount = Math.max(0, shared.host.fluidOutputTankCount());
			for (int i = 0; i < tankCount; i++) {
				try {
					if (!(shared.host.fluidOutputTank(i) instanceof OutputFluidTank tank)
							|| tank.isEmpty() || !tank.canExtractExternally()) continue;
					FluidStack stack = tank.getFluid();
					if (stack.isEmpty() || stack.getAmount() <= 0) continue;
					AEFluidKey key = getCachedFluidKey(i, stack);
					if (key != null) out.add(key, stack.getAmount());
				} catch (RuntimeException | LinkageError failure) {
					LogThrottle.error("ae2_external_fluid_listing",
							"外部库存桥读取流体失败，健康罐继续，罐位={}", i, failure);
				}
			}
		}
	}

	@Override
	public Component getDescription() {
		return DESCRIPTION;
	}

	/** 供应器阻挡需要看到原料；存储总线的可提取库存仍只公开产物。 */
	boolean containsPatternInput(Set<AEKey> patternInputs) {
		if (patternInputs.isEmpty() || !allows(TransmissionType.ITEM, false)) return false;
		int count = shared.centrifuge.productivebeesgenesis$getInputSlotCount();
		for (int i = 0; i < count; i++) {
			IInventorySlot slot = shared.centrifuge.productivebeesgenesis$getInputSlot(i);
			if (slot == null || slot.isEmpty()) continue;
			if (patternInputs.contains(AEItemKey.of(slot.getStack().getItem()))) return true;
		}
		return false;
	}

	private long extractItem(AEItemKey key, long amount, Actionable mode) {
		int slotCount = Math.max(0, shared.host.processes()) * 3;
		if (slotCount <= 0) return 0L;
		int start = Math.floorMod(shared.itemExtractCursor, slotCount);
		long extracted = 0L;
		int lastUsed = -1;
		var custody = OutputCustody.of(shared.sideConfiguration);
		for (int offset = 0; offset < slotCount && extracted < amount; offset++) {
			int index = (start + offset) % slotCount;
			if (custody.localItemBlocked(index) || Ae2OutputLedger.blocks(shared.host, index / 3, index % 3)
					|| index % 3 == 0 && shared.processor.smeltingOutputLocked(index / 3)) continue;
			IInventorySlot slot;
			ItemStack stack;
			try {
				slot = outputSlot(index);
				if (slot == null || slot.isEmpty()) continue;
				stack = slot.getStack();
				if (stack.isEmpty() || !key.matches(stack)) continue;
			} catch (RuntimeException | LinkageError failure) {
				LogThrottle.error("ae2_external_item_prepare",
						"外部库存桥物品提取准备失败，健康槽继续，槽位={}", index, failure);
				continue;
			}
			int requested = Math.min(stack.getCount(), SaturatingMath.saturatingToInt(amount - extracted));
			if (requested <= 0) break;
			int extractedNow;
			if (mode.isSimulate()) {
				extractedNow = requested;
			} else {
				int before = stack.getCount();
				try {
					extractedNow = Math.max(0, Math.min(requested, slot.shrinkStack(requested, Action.EXECUTE)));
				} catch (RuntimeException | LinkageError failure) {
					ItemStack committed = ((BasicInventorySlotAccessor) slot).productivebeesgenesis$getCurrent();
					if (committed.isEmpty()) {
						extractedNow = before;
					} else if (key.matches(committed)) {
						extractedNow = before - committed.getCount();
					} else {
						extractedNow = -1;
					}
					if (extractedNow < 0 || extractedNow > requested) throw failure;
					LogThrottle.error("ae2_external_item_debit_notification",
							"外部库存桥物品扣量已核对，返回实际抽取数量；槽位={} requested={} removed={}",
							index, requested, extractedNow, failure);
				}
			}
			if (extractedNow > 0) {
				extracted = SaturatingMath.saturatingAdd(extracted, extractedNow);
				lastUsed = index;
			}
		}
		if (!mode.isSimulate() && extracted > 0) {
			shared.itemSnapshotVersion = Long.MIN_VALUE;
			if (lastUsed >= 0) shared.itemExtractCursor = (lastUsed + 1) % slotCount;
			try {
				shared.host.productivebeesgenesis$onAe2PushComplete(SaturatingMath.saturatingToInt(extracted));
			} catch (RuntimeException | LinkageError failure) {
				LogThrottle.error("ae2_external_item_completion_notification",
						"外部库存桥物品扣量已提交，保留实际抽取回执；数量={}", extracted, failure);
			}
		}
		return Math.min(extracted, amount);
	}

	private long extractFluid(AEFluidKey key, long amount, Actionable mode) {
		int tankCount = Math.max(0, shared.host.fluidOutputTankCount());
		if (tankCount <= 0) return 0L;
		int start = Math.floorMod(shared.fluidExtractCursor, tankCount);
		long extracted = 0L;
		int lastUsed = -1;
		for (int offset = 0; offset < tankCount && extracted < amount; offset++) {
			int index = (start + offset) % tankCount;
			OutputFluidTank tank;
			FluidStack stack;
			try {
				if (!(shared.host.fluidOutputTank(index) instanceof OutputFluidTank output)
						|| output.isEmpty() || !output.canExtractExternally()) continue;
				tank = output;
				stack = tank.getFluid();
				if (stack.isEmpty() || !key.matches(stack)) continue;
			} catch (RuntimeException | LinkageError failure) {
				LogThrottle.error("ae2_external_fluid_prepare",
						"外部库存桥流体提取准备失败，健康罐继续，罐位={}", index, failure);
				continue;
			}
			int requested = Math.min(stack.getAmount(), SaturatingMath.saturatingToInt(amount - extracted));
			if (requested <= 0) break;
			int extractedNow;
			if (mode.isSimulate()) {
				extractedNow = requested;
			} else {
				extractedNow = tank.extractAmount(requested);
			}
			if (extractedNow > 0) {
				extracted = SaturatingMath.saturatingAdd(extracted, extractedNow);
				lastUsed = index;
			}
		}
		if (!mode.isSimulate() && extracted > 0) {
			if (lastUsed >= 0) shared.fluidExtractCursor = (lastUsed + 1) % tankCount;
			try {
				shared.host.productivebeesgenesis$onAe2FluidPushComplete();
			} catch (RuntimeException | LinkageError failure) {
				LogThrottle.error("ae2_external_fluid_completion_notification",
						"外部库存桥流体扣量已提交，保留实际抽取回执；数量={}", extracted, failure);
			}
		}
		return Math.min(extracted, amount);
	}

	private void refreshItemSnapshot() {
		long version = shared.centrifuge.productivebeesgenesis$outputContentsVersion();
		var custody = OutputCustody.of(shared.sideConfiguration);
		Ae2OutputLedger ledger = shared.host.productivebeesgenesis$getAe2StateHolder().getOutputLedger();
		boolean blockedPositions = custody.blocked() || ledger.size() > 0 || ledger.hasInvalidData()
				|| shared.processor.hasSmeltingOutputLocks();
		if (version == shared.itemSnapshotVersion && !blockedPositions && !shared.itemSnapshotHadBlockedPositions) return;
		int slotCount = Math.max(0, shared.host.processes()) * 3;
		if (shared.itemSnapshotKeys.length < slotCount) {
			shared.itemSnapshotKeys = new Object[slotCount];
			shared.itemSnapshotAmounts = new long[slotCount];
		}
		Object keyCache = shared.host.productivebeesgenesis$getAeItemKeyCache();
		AeItemKeyCache cache = keyCache instanceof AeItemKeyCache existing ? existing : null;
		int count = 0;
		boolean preparationFailed = false;
		for (int i = 0; i < slotCount; i++) {
			if (custody.localItemBlocked(i) || ledger.hasSlot(i / 3, i % 3)
					|| i % 3 == 0 && shared.processor.smeltingOutputLocked(i / 3)) continue;
			try {
				IInventorySlot slot = outputSlot(i);
				if (slot == null || slot.isEmpty()) continue;
				ItemStack stack = slot.getStack();
				if (stack.isEmpty() || stack.getCount() <= 0) continue;
				AEItemKey key = cache == null ? AEItemKey.of(stack) : cache.get(i, stack);
				if (key == null) continue;
				shared.itemSnapshotKeys[count] = key;
				shared.itemSnapshotAmounts[count] = stack.getCount();
				count++;
			} catch (RuntimeException | LinkageError failure) {
				preparationFailed = true;
				LogThrottle.error("ae2_external_item_listing",
						"外部库存桥读取物品失败，健康槽继续，槽位={}", i, failure);
			}
		}
		// 快照条数由输出槽位数量封顶（进程数×3），不会随「历史上出现过的物品种类」增长。
		// 旧实现复用一只 KeyCounter 并每轮 clear()：AE2 的 KeyCounter.clear() 只清内层
		// VariantCounter，外层按主键（Item）索引的子映射会永久保留归零条目，
		// 于是每轮 clear/add/iterator 的成本随历史物品种类单调增长（Mek-Engergistics 作者
		// 在 AE2NativeMachineAdapter 中记录过同类写法曾占服务端 77% tick）。改用定长数组后
		// 既无累积，也省掉了 out.addAll 的整表复制。
		shared.itemSnapshotCount = count;
		shared.itemSnapshotVersion = version;
		shared.itemSnapshotHadBlockedPositions = blockedPositions || preparationFailed;
	}

	private IInventorySlot outputSlot(int flatIndex) {
		int process = flatIndex / 3;
		return switch (flatIndex % 3) {
			case 0 -> shared.host.primaryOutputSlot(process);
			case 1 -> shared.host.secondaryOutputSlot(process);
			default -> shared.host.tertiaryOutputSlot(process);
		};
	}

	private AEFluidKey getCachedFluidKey(int index, FluidStack stack) {
		Ae2OutputStateHolder holder = shared.host.productivebeesgenesis$getAe2StateHolder();
		Object fluid = stack.getFluid();
		boolean componentsEmpty = !stack.hasTag();
		int componentsHash = componentsEmpty ? 0 : java.util.Objects.hashCode(stack.getTag());
		if (holder.getCachedFluidPushKeyFluid(index) == fluid
				&& holder.isCachedFluidPushKeyComponentsEmpty(index) == componentsEmpty
				&& (componentsEmpty
						|| holder.getCachedFluidPushKeyComponentsHash(index) == componentsHash)
				&& holder.getCachedFluidPushKey(index) instanceof AEFluidKey existing
				&& existing.matches(stack)) {
			return existing;
		}
		AEFluidKey created = AEFluidKey.of(stack);
		holder.setCachedFluidPushKey(index, created, fluid, componentsEmpty, componentsHash);
		return created;
	}

	private boolean allows(TransmissionType transmission, boolean output) {
		// 卸载时 holder 退役整代侧面视图，调用方缓存的原始 MEStorage 引用也必须同时失效。
		if (!(shared.host.productivebeesgenesis$getAe2StateHolder().getCentrifugeExternalStorageCache() instanceof Cache current)
				|| current.shared != shared || shared.host instanceof BlockEntity tile && tile.isRemoved()) return false;
		if (output && (OutputCustody.of(shared.sideConfiguration).externalOutputBlocked()
				|| shared.host.productivebeesgenesis$getAe2StateHolder().getOutputLedger().hasInvalidData())) {
			return false;
		}
		TileComponentConfig component = shared.sideConfiguration.getConfig();
		if (component == null) return false;
		ConfigInfo config = component.getConfig(transmission);
		if (config == null) return false;
		RelativeSide relativeSide = RelativeSide.fromDirections(
				shared.sideConfiguration.getDirection(), side);
		if (!config.isSideEnabled(relativeSide)) return false;
		DataType dataType = config.getDataType(relativeSide);
		ISlotInfo slotInfo = config.getSlotInfo(relativeSide);
		if (dataType == null || slotInfo == null || !slotInfo.isEnabled()) return false;
		return output
				? dataType.canOutput() && slotInfo.canOutput()
				: canInput(dataType) && slotInfo.canInput();
	}

	private static boolean canInput(DataType dataType) {
		return dataType == DataType.INPUT
				|| dataType == DataType.INPUT_1
				|| dataType == DataType.INPUT_2
				|| dataType == DataType.INPUT_OUTPUT;
	}

	private static final class Cache {
		private final SharedState shared;
		private final CentrifugeExternalAeStorage[] bySide =
				new CentrifugeExternalAeStorage[Direction.values().length];

		private Cache(SharedState shared) {
			this.shared = shared;
		}
	}

	private static final class SharedState {
		private final IAe2OutputHostBase host;
		private final IMekCentrifugeTile centrifuge;
		private final ISideConfiguration sideConfiguration;
		private final PbRecipeProcessor processor;
		/** 输出槽快照（复用定长数组，长度随进程数增长后被复用），仅服务端 tick 线程访问。 */
		private Object[] itemSnapshotKeys = new Object[0];
		private long[] itemSnapshotAmounts = new long[0];
		private int itemSnapshotCount;
		private long itemSnapshotVersion = Long.MIN_VALUE;
		private boolean itemSnapshotHadBlockedPositions;
		private int itemExtractCursor;
		private int fluidExtractCursor;
		private int inputCursor;

		private SharedState(IAe2OutputHostBase host, IMekCentrifugeTile centrifuge,
				ISideConfiguration sideConfiguration) {
			this.host = host;
			this.centrifuge = centrifuge;
			this.sideConfiguration = sideConfiguration;
			processor = sideConfiguration instanceof IFactoryPbDelegateAccess factory
					? factory.productivebeesgenesis$getPbProcessor()
					: ((TileEntityMekCentrifuge) sideConfiguration).productivebeesgenesis$getPbProcessor();
		}
	}
}
