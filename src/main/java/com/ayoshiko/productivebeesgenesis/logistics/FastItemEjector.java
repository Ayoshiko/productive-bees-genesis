package com.ayoshiko.productivebeesgenesis.logistics;

import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext;
import com.ayoshiko.productivebeesgenesis.mek.SameTickFailureGate;
import com.ayoshiko.productivebeesgenesis.util.LogThrottle;
import com.ayoshiko.productivebeesgenesis.util.RoundRobinSlotTraversal;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import mekanism.api.inventory.IInventorySlot;
import mekanism.common.capabilities.item.CursedTransporterItemHandler;
import mekanism.common.lib.inventory.TransitRequest;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.component.TileComponentEjector;
import mekanism.common.tile.component.config.ConfigInfo;
import mekanism.common.tile.component.config.DataType;
import mekanism.common.tile.component.config.slot.ISlotInfo;
import mekanism.common.tile.component.config.slot.InventorySlotInfo;
import mekanism.common.tile.transmitter.TileEntityLogisticalTransporterBase;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 自研高性能物品弹出通道（每台机器一份）。
 * <p>
 * <b>为什么不用 Mekanism 的 {@code outputItems}：</b>原版实现每个输出面每次只送走<b>一种</b>物品
 * （{@code TransitRequest.addToInventoryUnchecked} 插入成功即返回），构建弹出清单还要复制列表、
 * 洗牌、再用 {@code indexOf} 反查下标（O(n²)）。18 进程工厂有 54 个物品输出槽、同时产出十几种蜜脾，
 * 原版语义下每刻只能送走几种，其余容易积压。本通道批量遍历输出槽，昂贵目标用耗时预算
 * 控制后续调用，并且：
 * <ul>
 *   <li><b>先模拟再放入</b>（{@link ItemPushHelper}）：先算出目标能吃多少，再精确取出、插入，
 *       避免「取出后塞不下」的回填往返。</li>
 *   <li><b>轮转起点</b>：替代原版洗牌，同样避免靠后槽位饿死，但零分配、顺序跨刻可预测。</li>
	 *   <li><b>本刻拒收备忘</b>：完整物品身份和数量相同的零接收请求在本刻内复用；
	 *       下一真实刻重新探测，目标腾位后不额外等待。</li>
 * </ul>
 * <p>
 * <b>与 Mekanism 物流管道的兼容：</b>目标是 {@link CursedTransporterItemHandler}（逻辑运输管道）
 * 时直接使用公开的 {@link TransitRequest} 协议，保留输出颜色与路由信息，不修改原版弹出器。
 * <p>
 * 线程安全：仅服务端 tick 线程访问。
 *
 * @since 2.1.0
 */
public final class FastItemEjector {

	/** 目标解析与能力缓存 */
	private final NeighborItemTargets targets;
	private final TileEntityMekanism owner;

	/** 每个输出面独立计费，避免慢目标阻塞其它方向的普通容器。 */
	private final NeighborItemTransferState[] transferStates = new NeighborItemTransferState[6];
	private long targetVersion;

	/** 同刻重复调用拦截（时间加速模组会在同一游戏刻内多次 tick 机器） */
	private final SameTickFailureGate sameTickGate = new SameTickFailureGate();

	private int transporterCursor;

	/**
	 * @param tile 所属机器
	 */
	public FastItemEjector(TileEntityMekanism tile) {
		this.targets = new NeighborItemTargets(tile, this::onTargetInvalidated);
		this.owner = tile;
	}

	/** 侧面配置变更时调用。 */
	public void onConfigChanged() {
		targets.invalidate();
	}

	/**
	 * 逐刻弹出：把所有输出槽的物品送往所有输出面的相邻容器。
	 *
	 * @param tile          机器
	 * @param ejector       弹出器组件（用于判断自动弹出是否开启）
	 * @param itemConfig    ITEM 侧面配置
	 * @param gameTime      当前游戏刻
	 * @param outputVersion 输出槽内容版本（用于同刻拦截）
	 * @param hasOutput     输出槽当前是否有物品（O(1) 读取）
	 */
	public void tick(TileEntityMekanism tile, TileComponentEjector ejector,
			@Nullable ConfigInfo itemConfig, long gameTime, long outputVersion, boolean hasOutput) {
		if (OutputCustody.of(owner).externalOutputBlocked() || itemConfig == null || !ejector.isEjecting(itemConfig, TransmissionType.ITEM)) return;
		if (!hasOutput) {
			sameTickGate.clear();
			return;
		}
		List<Direction> sides = targets.outputSides(itemConfig);
		if (sides.isEmpty()) return;
		if (sameTickGate.shouldSkip(gameTime, outputVersion)) return;

		long observedTargetVersion = targetVersion;
		long moved = 0L;
		for (DataType dataType : itemConfig.getSupportedDataTypes()) {
			if (!dataType.canOutput()) continue;
			ISlotInfo slotInfo = itemConfig.getSlotInfo(dataType);
			if (!(slotInfo instanceof InventorySlotInfo inventorySlotInfo)) continue;
			List<IInventorySlot> slots = inventorySlotInfo.getSlots();
			if (slots.isEmpty()) continue;
			for (Direction side : sides) {
				if (itemConfig.getDataType(mekanism.api.RelativeSide.fromDirections(
						tile.getDirection(), side)) != dataType) {
					continue; // 该方向配置的是别的 DataType，槽位集合不同
				}
				IItemHandler target;
				try {
					target = targets.handler(side);
				} catch (RuntimeException | LinkageError error) {
					LogThrottle.error("neighbor_output_capability", "相邻物品输出能力查询失败，pos={} side={}",
							owner.getBlockPos(), side, error);
					continue;
				}
				if (target == null) continue;
				if (target instanceof CursedTransporterItemHandler) {
					moved += pushToTransporter(tile, ejector, slots, side);
					continue;
				}
				moved += pushSlots(slots, transferState(side, target), gameTime);
			}
		}

		if (moved > 0L || observedTargetVersion != targetVersion) {
			sameTickGate.clear();
		} else {
			sameTickGate.recordFailure(gameTime, outputVersion);
		}
	}

	/** 通过 Mekanism 公共路由协议向逻辑运输管道发送一种物品。 */
	private long pushToTransporter(TileEntityMekanism tile, TileComponentEjector ejector,
			List<IInventorySlot> slots, Direction side) {
		var custody = OutputCustody.of(owner);
		if (custody.externalOutputBlocked()) return 0;
		for (int offset = 0; offset < slots.size(); offset++) {
			int index = RoundRobinSlotTraversal.index(transporterCursor, offset, slots.size());
			IInventorySlot slot = slots.get(index);
			int count;
			try {
				if (slot == null || slot.isEmpty()) continue;
				count = slot.getCount();
			} catch (RuntimeException | LinkageError error) {
				LogThrottle.error("neighbor_output_source_prepare", "物品弹出源槽读取失败，pos={} slot={}，其它槽继续输出",
						owner.getBlockPos(), index, error);
				continue;
			}
			ItemStack taken = slot.extractItem(count, Action.EXECUTE, AutomationType.EXTERNAL);
			if (taken.isEmpty()) continue;
			transporterCursor = RoundRobinSlotTraversal.advance(index, slots.size());
			int handed;
			try {
				handed = custody.handoffItem(taken, "transporter", () -> {
					var request = TransitRequest.simple(taken.copy());
					var neighbor = LoadedBlockEntities.get(tile.getLevel(), tile.getBlockPos().relative(side));
					if (!(neighbor instanceof TileEntityLogisticalTransporterBase transporter)) return 0;
					var response = transporter.getTransmitter().insert(tile, request, ejector.getOutputColor(), true, 0);
					return response.isEmpty() ? 0 : response.getSendingAmount();
				});
			} catch (RuntimeException | LinkageError failure) {
				handed = 0;
				LogThrottle.error("transporter_handoff_preparation", "运输管道交接登记失败，尚未调用接收方；已取物品原样回填，pos={} slot={}",
						owner.getBlockPos(), index, failure);
			}
			ItemStack rest = taken.copyWithCount(taken.getCount() - handed);
			if (!rest.isEmpty()) returnHome(slots, slot, rest);
			return handed;
		}
		return 0;
	}

	/**
	 * 产物直通：把还没进输出槽的产物直接送给相邻容器。
	 * <p>
	 * 产物仍由调用方缓冲持有，直接插入拷贝并按剩余量记账，省去重复模拟。
	 * 拒收备忘与耗时预算在本刻共享；未接收部分继续回落本地输出。
	 *
	 * @param ejector    弹出器组件
	 * @param itemConfig ITEM 侧面配置
	 * @param stack      待推送产物（不修改）
	 * @param gameTime   当前游戏刻（用于共享该刻的耗时预算）
	 * @return 实际被接收的数量
	 */
	public int pushDirect(TileComponentEjector ejector, @Nullable ConfigInfo itemConfig,
			ItemStack stack, long gameTime) {
		return pushDirect(ejector, itemConfig, stack, stack.getCount(), gameTime);
	}

	public int pushDirect(TileComponentEjector ejector, @Nullable ConfigInfo itemConfig,
			ItemStack stack, int amount, long gameTime) {
		if (OutputCustody.of(owner).externalOutputBlocked() || stack.isEmpty() || amount <= 0 || itemConfig == null) return 0;
		if (!ejector.isEjecting(itemConfig, TransmissionType.ITEM)) return 0;
		List<Direction> sides = targets.outputSides(itemConfig);
		if (sides.isEmpty()) return 0;

		int total = amount;
		int inserted = 0;
		for (Direction side : sides) {
			if (inserted >= total || OutputCustody.of(owner).externalOutputBlocked()) break;
			IItemHandler target;
			try {
				target = targets.handler(side);
			} catch (RuntimeException | LinkageError error) {
				LogThrottle.error("neighbor_output_capability", "相邻物品输出能力查询失败，pos={} side={}",
						owner.getBlockPos(), side, error);
				continue;
			}
			// 逻辑运输管道必须从真实输出槽构建 TransitRequest；未入槽产物先回落输出槽，
			// 再由逐刻快速通道按颜色与路由协议发送。
			if (target == null || target instanceof CursedTransporterItemHandler) continue;
			NeighborItemTransferState state = transferState(side, target);
			if (!state.budget.canAttempt(gameTime, true)) continue;
			int want = total - inserted;
			if (state.isRejected(stack, want, gameTime)) continue;
			ItemStack offered = stack.copyWithCount(want);
			long started = System.nanoTime();
			try {
				ItemStack leftover = ItemPushHelper.insert(target, offered, OutputCustody.of(owner),
						side.toString(), state::isValid);
				int accepted = Math.max(0, want - (leftover.isEmpty() ? 0 : leftover.getCount()));
				inserted += accepted;
				if (accepted == 0) {
					state.rememberRejected(offered, gameTime);
				} else if (!OutputCustody.of(owner).externalOutputBlocked()) {
					state.recordSuccess();
				}
			} finally {
				state.budget.record(gameTime, true, System.nanoTime() - started);
			}
		}
		if (inserted > 0) {
			sameTickGate.clear();
		}
		return Math.max(0, Math.min(total, inserted));
	}

	/** 把一组输出槽尽量送进一个目标，返回搬运数量。 */
	private long pushSlots(List<IInventorySlot> slots, NeighborItemTransferState state, long gameTime) {
		int slotCount = slots.size();
		state.prepareSlots(slots);
		int start = RoundRobinSlotTraversal.normalize(state.slotCursor, slotCount);
		long moved = 0L;
		for (int offset = 0; offset < slotCount; offset++) {
			if (!state.isValid() || OutputCustody.of(owner).externalOutputBlocked()
					|| !state.budget.canAttempt(gameTime, false)) break;
			int slotIndex = RoundRobinSlotTraversal.index(start, offset, slotCount);
			state.slotCursor = RoundRobinSlotTraversal.advance(slotIndex, slotCount);
			IInventorySlot slot = slots.get(slotIndex);
			NeighborItemTransferState.SlotBinding binding;
			ItemStack available;
			try {
				if (slot == null || slot.isEmpty()) continue;
				binding = state.binding(slotIndex, slot);
				if (state.isRejected(binding, gameTime)) continue;
				// EXTERNAL 模拟抽取尊重真实槽位提取谓词，此阶段尚未扣除任何资产。
				available = slot.extractItem(slot.getCount(), Action.SIMULATE, AutomationType.EXTERNAL);
				if (available.isEmpty() || state.isRejected(available, gameTime, binding)) continue;
			} catch (RuntimeException | LinkageError error) {
				LogThrottle.error("neighbor_output_source_prepare", "物品弹出源槽读取失败，pos={} slot={}，其它槽继续输出",
						owner.getBlockPos(), slotIndex, error);
				continue;
			}

			long started = System.nanoTime();
			try {
				int accepted;
				try {
					accepted = ItemPushHelper.simulateInsert(state.target, available, state::isValid);
				} catch (RuntimeException | LinkageError error) {
					LogThrottle.error("neighbor_output_simulation", "相邻物品输出模拟失败，源槽未扣量，pos={} slot={}",
							owner.getBlockPos(), slotIndex, error);
					break;
				}
				if (accepted <= 0) {
					state.rememberRejected(available, gameTime, binding);
					continue;
				}
				if (!state.isValid()) break;
				ItemStack taken = slot.extractItem(accepted, Action.EXECUTE, AutomationType.EXTERNAL);
				if (taken.isEmpty()) continue;
				ItemStack leftover = ItemPushHelper.insert(state.target, taken, OutputCustody.of(owner),
						"neighbor", state::isValid);
				int transferred = taken.getCount() - (leftover.isEmpty() ? 0 : leftover.getCount());
				moved += transferred;
				if (transferred > 0 && !OutputCustody.of(owner).externalOutputBlocked()) {
					state.recordSuccess();
				} else if (transferred == 0) {
					state.rememberRejected(taken, gameTime);
				}
				if (!leftover.isEmpty()) returnHome(slots, slot, leftover);
			} finally {
				state.budget.record(gameTime, false, System.nanoTime() - started);
			}
		}
		return moved;
	}

	/**
	 * 目标违反 simulate/execute 一致性时把剩余物品放回机器，绝不丢物。
	 * <br/>
	 * 先放回原槽（刚抽走必然有空间），再尝试同组其它槽；使用 INTERNAL 以通过输出槽的
	 * 「仅内部可插入」谓词。
	 */
	private void returnHome(List<IInventorySlot> slots, IInventorySlot source, ItemStack leftover) {
		ItemStack remaining = leftover.copy();
		OutputCustody custody = OutputCustody.of(owner);
		for (int i = -1; i < slots.size() && !remaining.isEmpty(); i++) {
			IInventorySlot slot = i < 0 ? source : slots.get(i);
			if (slot == null || i >= 0 && slot == source) continue;
			int physicalSlot;
			ItemStack before;
			try {
				physicalSlot = outputSlotIndex(slot);
				if (custody.localItemBlocked(physicalSlot)) continue;
				before = slot.getStack();
			} catch (RuntimeException | LinkageError error) {
				LogThrottle.error("neighbor_output_return_prepare", "物品余量回填准备失败，pos={}，余量保管并尝试其它槽",
						owner.getBlockPos(), error);
				continue;
			}
			ItemStack offered = remaining.copy();
			try {
				int handed = (int) custody.localItem(physicalSlot).handoffLocalItem(offered, offered.getCount(), before,
						"return-home:" + physicalSlot, slot::getStack, () -> ItemPushHelper.accepted(offered,
								slot.insertItem(offered.copy(), Action.EXECUTE, AutomationType.INTERNAL)));
				remaining.shrink(handed);
			} catch (RuntimeException | LinkageError error) {
				LogThrottle.error("neighbor_output_return_prepare", "物品余量回填登记失败，pos={} slot={}，已抽取余量继续保管",
						owner.getBlockPos(), physicalSlot, error);
			}
		}
		if (!remaining.isEmpty()) custody.retainItem(remaining, "return-home-full");
	}

	private int outputSlotIndex(IInventorySlot slot) {
		if (owner instanceof TileEntityMekApiary apiary) {
			int index = apiary.getOutputSlots().indexOf(slot);
			if (index >= 0) return index;
		} else if (owner instanceof PbRecipeContext context) {
			for (int lane = 0; lane < context.processes(); lane++) {
				if (context.primaryOutputSlot(lane) == slot) return lane * 3;
				if (context.secondaryOutputSlot(lane) == slot) return lane * 3 + 1;
				if (context.tertiaryOutputSlot(lane) == slot) return lane * 3 + 2;
			}
		}
		throw new IllegalStateException("Unregistered local output slot");
	}

	private NeighborItemTransferState transferState(Direction side, IItemHandler target) {
		int index = side.ordinal();
		NeighborItemTransferState state = transferStates[index];
		if (state == null || state.target != target) {
			if (state != null) state.invalidate();
			state = new NeighborItemTransferState(target);
			transferStates[index] = state;
		}
		return state;
	}

	private void onTargetInvalidated(Direction side) {
		int index = side.ordinal();
		NeighborItemTransferState state = transferStates[index];
		if (state != null) state.invalidate();
		transferStates[index] = null;
		targetVersion++;
		sameTickGate.clear();
	}

}
