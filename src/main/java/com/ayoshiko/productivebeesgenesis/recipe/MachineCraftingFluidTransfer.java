package com.ayoshiko.productivebeesgenesis.recipe;

import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeNbtKeys;
import com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankNbtCodec;
import com.ayoshiko.productivebeesgenesis.port.ForgeNbt;
import mekanism.api.DataHandlerUtils;
import mekanism.api.NBTConstants;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;

/** Plans the full fluid layout before writing an upgraded machine item. */
final class MachineCraftingFluidTransfer {
	private static final String MULTI_TANKS = MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS;
	private static final String LEGACY_TANK = MekCentrifugeNbtKeys.NBT_KEY_CENTRIFUGE_FLUID;

	private MachineCraftingFluidTransfer() {
	}

	static void transfer(List<ItemStack> inputs, ItemStack result, RegistryAccess registries) {
		List<FluidStack> fluids = new ArrayList<>();
		for (ItemStack input : inputs) {
			read(input.getTagElement("BlockEntityTag"), fluids, registries);
		}
		if (fluids.isEmpty()) {
			return;
		}
		if (!(result.getItem() instanceof BlockItem item) || !(item.getBlock() instanceof EntityBlock block)
				|| !(block.newBlockEntity(BlockPos.ZERO, item.getBlock().defaultBlockState()) instanceof TileEntityMekanism tile)) {
			throw new IllegalArgumentException("Machine has no fluid receiver");
		}
		var tanks = tile.getFluidTanks(null);
		FluidStack[] layout = MultiFluidTankNbtCodec.plan(fluids, tanks);
		for (int index = 0; index < layout.length; index++) {
			tanks.get(index).setStack(layout[index]);
		}
		CompoundTag data = result.getOrCreateTagElement("BlockEntityTag");
		data.put(NBTConstants.FLUID_TANKS, DataHandlerUtils.writeContainers(tanks));
		data.remove(LEGACY_TANK);
		data.remove(MULTI_TANKS);
		if (layout.length > 1) {
			data.put(MULTI_TANKS, MultiFluidTankNbtCodec.encode(List.of(layout)));
		}
	}

	private static void read(CompoundTag data, List<FluidStack> fluids, RegistryAccess registries) {
		if (data == null) {
			return;
		}
		if (data.contains(MULTI_TANKS)) {
			fluids.addAll(MultiFluidTankNbtCodec.decode(data.get(MULTI_TANKS), registries));
		} else if (data.contains(NBTConstants.FLUID_TANKS)) {
			Tag stored = data.get(NBTConstants.FLUID_TANKS);
			if (!(stored instanceof ListTag tanks) || !tanks.isEmpty() && tanks.getElementType() != Tag.TAG_COMPOUND) {
				throw new IllegalArgumentException("Invalid stored fluid tanks");
			}
			for (Tag entry : tanks) {
				CompoundTag tank = (CompoundTag) entry;
				if (tank.contains("stored")) {
					fluids.add(ForgeNbt.readFluid(tank.get("stored")).orElseThrow());
				}
			}
		} else if (data.contains(LEGACY_TANK)) {
			fluids.add(ForgeNbt.readFluid(data.getCompound(LEGACY_TANK).get("Fluid")).orElseThrow());
		}
	}
}
