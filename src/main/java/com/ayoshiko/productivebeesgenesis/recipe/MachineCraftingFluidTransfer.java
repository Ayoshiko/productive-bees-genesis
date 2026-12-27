package com.ayoshiko.productivebeesgenesis.recipe;

import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeNbtKeys;
import com.ayoshiko.productivebeesgenesis.mek.MekSavedSlot;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext;
import com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankNbtCodec;
import mekanism.api.DataHandlerUtils;
import mekanism.api.NBTConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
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
		List<Integer> positions = new ArrayList<>();
		OutputCustody pending = null;
		for (ItemStack input : inputs) {
			CompoundTag data = input.getTagElement("BlockEntityTag");
			if (data == null) continue;
			Tag receipt = data.get("output_custody");
			if (receipt != null && (!(receipt instanceof CompoundTag request) || !request.isEmpty())) {
				if (inputs.size() > 1) throw new IllegalArgumentException("Cannot merge pending output requests");
				pending = new OutputCustody(() -> {});
				pending.loadRaw(registries, receipt);
			}
			read(input, data, fluids, positions, registries);
		}
		if (fluids.isEmpty() && pending == null) return;
		var tile = LegacyMachineInventory.tile(result);
		if (tile == null) throw new IllegalArgumentException("Machine has no fluid receiver");
		var tanks = tile.getFluidTanks(null);
		if (pending != null && !pending.fluidRequestsFit(tanks.size())) {
			throw new IllegalArgumentException("A pending output cannot lose its tank");
		}
		if (fluids.isEmpty()) return;
		FluidStack[] layout = MultiFluidTankNbtCodec.plan(fluids, tanks, positions);
		if (pending != null) {
			for (int i = 0; i < fluids.size(); i++) {
				int index = positions.get(i);
				if (index < 0 || index >= layout.length || !fluids.get(i).isFluidStackIdentical(layout[index])) {
					throw new IllegalArgumentException("A pending output cannot change tank positions");
				}
			}
		}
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

	private static void read(ItemStack input, CompoundTag data, List<FluidStack> fluids, List<Integer> positions,
			RegistryAccess registries) {
		Tag multi = data.get(MULTI_TANKS);
		List<FluidStack> nativeFluids = new ArrayList<>();
		List<Integer> indices = new ArrayList<>();
		boolean nativeInventory = data.contains(NBTConstants.FLUID_TANKS);
		if (nativeInventory) {
			Tag stored = data.get(NBTConstants.FLUID_TANKS);
			if (!(stored instanceof ListTag tanks) || !tanks.isEmpty() && tanks.getElementType() != Tag.TAG_COMPOUND) {
				throw new IllegalArgumentException("Invalid stored fluid tanks");
			}
			int previous = -1;
			int limit = !tanks.isEmpty() && LegacyMachineInventory.tile(input) instanceof PbRecipeContext context
					? context.processes() : 1;
			for (Tag entry : tanks) {
				CompoundTag tank = (CompoundTag) entry;
				int index = MekSavedSlot.index(tank, NBTConstants.TANK);
				if (tank.size() != 2 || index <= previous || index >= limit
						|| !tank.contains(NBTConstants.STORED, Tag.TAG_COMPOUND)) {
					throw new IllegalArgumentException("Invalid stored fluid position");
				}
				previous = index;
				indices.add(index);
				nativeFluids.add(MultiFluidTankNbtCodec.decodeFluid(tank.get(NBTConstants.STORED)));
			}
		}
		if (multi != null && !MultiFluidTankNbtCodec.isEmptyInventory(multi)) {
			var saved = MultiFluidTankNbtCodec.decode(multi, registries);
			if (nativeInventory || data.contains(NBTConstants.REDSTONE, Tag.TAG_BYTE)) {
				if (saved.size() != nativeFluids.size()) throw new IllegalArgumentException("Conflicting multi-tank inventory");
				for (int i = 0; i < saved.size(); i++) {
					if (!saved.get(i).isFluidStackIdentical(nativeFluids.get(i))
							|| !MultiFluidTankNbtCodec.matchesNativeEntry(data.getList(NBTConstants.FLUID_TANKS, Tag.TAG_COMPOUND)
									.getCompound(i), indices.get(i), (CompoundTag) multi, i))
						throw new IllegalArgumentException("Conflicting saved fluid at " + i);
				}
			} else {
				nativeFluids.addAll(saved);
				for (int i = 0; i < saved.size(); i++) indices.add(-1);
			}
		}
		if (data.contains(LEGACY_TANK)) {
			var legacy = data.getCompound(LEGACY_TANK);
			if (legacy.size() != 1) throw new IllegalArgumentException("Invalid legacy fluid inventory");
			var saved = MultiFluidTankNbtCodec.decodeFluid(legacy.get("Fluid"));
			if (nativeInventory || !nativeFluids.isEmpty()) {
				if (nativeFluids.size() != 1 || indices.get(0) > 0 || !saved.isFluidStackIdentical(nativeFluids.get(0)))
					throw new IllegalArgumentException("Conflicting legacy fluid inventory");
			} else {
				nativeFluids.add(saved);
				indices.add(0);
			}
		}
		fluids.addAll(nativeFluids);
		positions.addAll(indices);
	}
}
