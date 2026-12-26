package com.ayoshiko.productivebeesgenesis.logistics;

import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.component.TileComponentConfig;
import mekanism.common.tile.component.config.ConfigInfo;
import mekanism.common.tile.component.config.DataType;
import mekanism.common.tile.interfaces.ISideConfiguration;
import mekanism.api.RelativeSide;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.common.util.NonNullConsumer;
import net.minecraftforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 输出面相邻容器目标解析与缓存（每台机器一份）。
 * <p>
 * <b>职责：</b>回答两个问题 —— 「哪些方向被配置成了物品输出面」以及「那个方向上现在有没有可用的
 * {@link IItemHandler}」。逐刻弹出与产物直通共用同一份结果。
 * <p>
 * <b>性能设计：</b>
 * <ul>
 *   <li>方向列表按「朝向 + 侧面配置」缓存，只有玩家转动机器或改侧面配置时才重建
 *       （侧面配置变更由 {@link TileComponentConfig#addConfigChangeListener} 主动通知）。</li>
 *   <li>从已加载的邻居获取能力。能力失效时，同步撤销该方向的预算、拒收记录和进行中的调用。</li>
 * </ul>
 * <p>
 * 线程安全：仅服务端 tick 线程访问。
 *
 * @since 2.1.0
 */
public final class NeighborItemTargets {

	/** 所属机器 */
	private final TileEntityMekanism tile;
	private final Consumer<Direction> onInvalidated;
	private final Map<Direction, Watch> watches = new EnumMap<>(Direction.class);

	/** 当前输出方向列表（按侧面配置解析） */
	private final List<Direction> outputSides = new ArrayList<>(6);

	/** 目标列表是否有效（false 表示需要重建） */
	private boolean sidesValid;

	/** 上次解析时机器的朝向 */
	@Nullable
	private Direction cachedFacing;

	/**
	 * @param tile 所属机器（需实现 Mekanism 的侧面配置接口）
	 */
	public NeighborItemTargets(TileEntityMekanism tile) {
		this(tile, ignored -> {});
	}

	NeighborItemTargets(TileEntityMekanism tile, Consumer<Direction> onInvalidated) {
		this.tile = tile;
		this.onInvalidated = onInvalidated;
	}

	/** 侧面配置或朝向变化时调用，下次访问重新解析方向集合。 */
	public void invalidate() {
		sidesValid = false;
		for (Watch watch : watches.values()) watch.detach();
		watches.clear();
		for (Direction side : Direction.values()) onInvalidated.accept(side);
	}

	/**
	 * 返回被配置为物品输出的方向列表。
	 *
	 * @param itemConfig 机器的 ITEM 侧面配置（null 时返回空列表）
	 * @return 输出方向列表（内部复用，调用方只读）
	 */
	public List<Direction> outputSides(@Nullable ConfigInfo itemConfig) {
		Direction facing = tile.getDirection();
		if (!sidesValid || facing != cachedFacing) {
			rebuild(itemConfig, facing);
		}
		return outputSides;
	}

	/**
	 * 取某个方向上的相邻容器。
	 *
	 * @param side 方向
	 * @return 相邻容器；不存在时返回 null
	 */
	@Nullable
	public IItemHandler handler(Direction side) {
		BlockEntity neighbor = tile.isRemoved() ? null
				: LoadedBlockEntities.get(tile.getLevel(), tile.getBlockPos().relative(side));
		var capability = neighbor == null ? LazyOptional.<IItemHandler>empty()
				: neighbor.getCapability(ForgeCapabilities.ITEM_HANDLER, side.getOpposite());
		var previous = watches.get(side);
		if (previous != null && previous.capability != capability) {
			previous.detach();
			watches.remove(side);
			if (!capability.isPresent()) onInvalidated.accept(side);
		}
		if (!capability.isPresent()) return null;
		if (previous == null || previous.capability != capability) {
			var watch = new Watch(this, side, capability);
			watches.put(side, watch);
			capability.addListener(watch);
		}
		var handler = capability.orElse(null);
		return capability.isPresent() ? handler : null;
	}

	/** 邻居可能比源机器活得久，监听器不得反向保活源区块。 */
	private static final class Watch implements NonNullConsumer<LazyOptional<IItemHandler>> {
		private final WeakReference<NeighborItemTargets> owner;
		private final Direction side;
		private final LazyOptional<IItemHandler> capability;

		private Watch(NeighborItemTargets owner, Direction side, LazyOptional<IItemHandler> capability) {
			this.owner = new WeakReference<>(owner);
			this.side = side;
			this.capability = capability;
		}

		private void detach() {
			if (capability.isPresent()) capability.removeListener(this);
		}

		@Override
		public void accept(LazyOptional<IItemHandler> invalidated) {
			var targets = owner.get();
			if (targets != null && targets.watches.remove(side, this)) targets.onInvalidated.accept(side);
		}
	}

	/** 是否存在任何输出方向（快速短路用）。 */
	public boolean hasAnyOutputSide(@Nullable ConfigInfo itemConfig) {
		return !outputSides(itemConfig).isEmpty();
	}

	private void rebuild(@Nullable ConfigInfo itemConfig, Direction facing) {
		if (cachedFacing != null && cachedFacing != facing) invalidate();
		outputSides.clear();
		cachedFacing = facing;
		sidesValid = true;
		if (itemConfig == null) return;
		for (RelativeSide side : RelativeSide.values()) {
			if (!itemConfig.isSideEnabled(side)) continue;
			DataType dataType = itemConfig.getDataType(side);
			if (dataType == null || !dataType.canOutput()) continue;
			if (itemConfig.getSlotInfo(dataType) == null) continue;
			Direction direction = side.getDirection(facing);
			if (!outputSides.contains(direction)) outputSides.add(direction);
		}
	}

	/**
	 * 便捷入口：从机器身上取 ITEM 侧面配置。
	 *
	 * @param tile 机器
	 * @return ITEM 的 {@link ConfigInfo}；机器没有侧面配置组件时返回 null
	 */
	@Nullable
	public static ConfigInfo itemConfig(TileEntityMekanism tile) {
		if (!(tile instanceof ISideConfiguration sideConfiguration)) return null;
		TileComponentConfig config = sideConfiguration.getConfig();
		return config == null ? null : config.getConfig(TransmissionType.ITEM);
	}
}
