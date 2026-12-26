package com.ayoshiko.productivebeesgenesis.logistics;

import mekanism.api.RelativeSide;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.component.TileComponentConfig;
import mekanism.common.tile.component.config.ConfigInfo;
import mekanism.common.tile.component.config.DataType;
import mekanism.common.tile.interfaces.ISideConfiguration;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fluids.capability.IFluidHandler;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** 缓存流体输出方向，交接期间使用邻居提供的 Forge 能力凭据判断失效。 */
public final class NeighborFluidTargets {

	private final TileEntityMekanism tile;
	private final List<Direction> outputSides = new ArrayList<>(6);
	private boolean sidesValid;
	@Nullable
	private Direction cachedFacing;

	public NeighborFluidTargets(TileEntityMekanism tile) {
		this.tile = tile;
	}

	public void invalidate() {
		sidesValid = false;
	}

	/** 返回配置为流体输出的世界方向；内部列表跨 tick 复用。 */
	public List<Direction> outputSides(@Nullable ConfigInfo fluidConfig) {
		Direction facing = tile.getDirection();
		if (!sidesValid || facing != cachedFacing) rebuild(fluidConfig, facing);
		return outputSides;
	}

	@Nullable
	public IFluidHandler handler(Direction side) {
		return capability(side).orElse(null);
	}

	LazyOptional<IFluidHandler> capability(Direction side) {
		if (tile.isRemoved()) return LazyOptional.empty();
		BlockEntity neighbor = LoadedBlockEntities.get(tile.getLevel(), tile.getBlockPos().relative(side));
		return neighbor == null ? LazyOptional.empty() : neighbor.getCapability(
				ForgeCapabilities.FLUID_HANDLER, side.getOpposite());
	}

	private void rebuild(@Nullable ConfigInfo fluidConfig, Direction facing) {
		outputSides.clear();
		cachedFacing = facing;
		sidesValid = true;
		if (fluidConfig == null) return;
		for (RelativeSide side : RelativeSide.values()) {
			if (!fluidConfig.isSideEnabled(side)) continue;
			DataType dataType = fluidConfig.getDataType(side);
			if (dataType == null || !dataType.canOutput()) continue;
			if (fluidConfig.getSlotInfo(dataType) == null) continue;
			Direction direction = side.getDirection(facing);
			if (!outputSides.contains(direction)) outputSides.add(direction);
		}
	}

	@Nullable
	public static ConfigInfo fluidConfig(TileEntityMekanism tile) {
		if (!(tile instanceof ISideConfiguration sideConfiguration)) return null;
		TileComponentConfig config = sideConfiguration.getConfig();
		return config == null ? null : config.getConfig(TransmissionType.FLUID);
	}
}
