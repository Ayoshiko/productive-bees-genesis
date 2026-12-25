package com.ayoshiko.productivebeesgenesis.recipe;

import com.ayoshiko.productivebeesgenesis.logistics.GenesisTileComponentEjector;
import com.ayoshiko.productivebeesgenesis.mek.ItemBlockMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeContainerRegistrar;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeNbtKeys;
import com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankNbtCodec;
import mekanism.api.SerializationConstants;
import mekanism.api.fluid.IExtendedFluidTank;
import mekanism.common.attachments.containers.ContainerType;
import mekanism.common.attachments.containers.fluid.AttachedFluids;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.neoforged.neoforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 从保存的流体栈迁移到目标罐布局，不用源物品的创建器重建已拆卸机器。 */
final class MachineCraftingFluidTransfer {

	private MachineCraftingFluidTransfer() {
	}

	static boolean transfer(List<ItemStack> inputs, ItemStack result, HolderLookup.Provider provider) {
		boolean rebuildInventory = false;
		AttachedFluids layout;
		if (result.getItem() instanceof ItemBlockMekCentrifuge centrifuge) {
			layout = new AttachedFluids(new ArrayList<>(Collections.nCopies(
					MekCentrifugeContainerRegistrar.getCraftingFluidTankCount(centrifuge), FluidStack.EMPTY)));
			rebuildInventory = inputs.size() > 1 || layout.containers().size() == 1
					&& ContainerType.FLUID.getOrEmpty(inputs.getFirst()).containers().size() > 1;
		} else {
			layout = ContainerType.FLUID.createNewAttachment(result);
		}
		result.set(ContainerType.FLUID.getComponentType(), layout);
		List<IExtendedFluidTank> target = ContainerType.FLUID.createHandler(result).getContainers();
		for (ItemStack input : inputs) {
			List<FluidStack> source = ContainerType.FLUID.getOrEmpty(input).containers();
			CustomData data = input.get(DataComponents.BLOCK_ENTITY_DATA);
			if (data != null && data.contains(MultiFluidTankNbtCodec.CONFLICTING_ATTACHMENT)) return false;
			if (rebuildInventory && data != null && !matchesSavedInventory(data.copyTag(), source, provider)) return false;
			for (int index = 0; index < source.size(); index++) {
				FluidStack remaining = source.get(index);
				if (remaining.isEmpty()) {
					continue;
				}
				if (index < target.size()) {
					remaining = mergeIntoTank(target.get(index), remaining);
				}
				for (int tank = 0; tank < target.size() && !remaining.isEmpty(); tank++) {
					if (tank != index) {
						remaining = mergeIntoTank(target.get(tank), remaining);
					}
				}
				if (!remaining.isEmpty()) {
					return false;
				}
			}
		}
		if (rebuildInventory) saveMergedInventory(result, target, provider);
		return true;
	}

	/** 单罐附件可能只包含原库存的一部分。合并机器或压缩罐位前必须逐台核对。 */
	private static boolean matchesSavedInventory(CompoundTag nbt, List<FluidStack> source, HolderLookup.Provider provider) {
		if (GenesisTileComponentEjector.savedCustody(nbt) != null) return false;
		Tag nativeData = nbt.get(SerializationConstants.FLUID_TANKS);
		if (nativeData != null && !(nativeData instanceof ListTag)) return false;
		ListTag entries = (ListTag) nativeData;
		Tag raw = nbt.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS);
		List<FluidStack> saved = raw == null || MultiFluidTankNbtCodec.isEmptyInventory(raw)
				? null : MultiFluidTankNbtCodec.decode(raw, provider);
		Tag legacy = nbt.get(MekCentrifugeNbtKeys.NBT_KEY_CENTRIFUGE_FLUID);
		if (legacy != null && (!(legacy instanceof CompoundTag single) || single.size() != 1 || source.isEmpty()
				|| source.getFirst().isEmpty() || !source.getFirst().save(provider).equals(single.get("Fluid")))) return false;
		int ordinal = 0;
		for (int index = 0; index < source.size(); index++) {
			FluidStack fluid = source.get(index);
			if (fluid.isEmpty()) continue;
			if (entries != null && (ordinal >= entries.size() || !MultiFluidTankNbtCodec.matchesNativeEntry(
					entries.getCompound(ordinal), index, fluid.save(provider)))) return false;
			if (saved != null && (ordinal >= saved.size() || !FluidStack.matches(saved.get(ordinal), fluid))) return false;
			ordinal++;
		}
		return (entries == null || entries.size() == ordinal) && (saved == null || saved.size() == ordinal);
	}

	/** 切换模式后附件长度可能不同，方块数据必须能独立恢复合成后的全部库存。 */
	private static void saveMergedInventory(ItemStack result, List<IExtendedFluidTank> tanks, HolderLookup.Provider provider) {
		CustomData data = result.get(DataComponents.BLOCK_ENTITY_DATA);
		if (data == null && tanks.stream().allMatch(IExtendedFluidTank::isEmpty)) return;
		CompoundTag nbt = data == null ? new CompoundTag() : data.copyTag();
		if (data == null) {
			var block = ((ItemBlockMekCentrifuge) result.getItem()).getBlock();
			nbt.putString("id", ApiaryCraftingDataTransfer.resolveBlockEntityTypeId(block));
		}
		nbt.remove(SerializationConstants.FLUID_TANKS);
		nbt.remove(MekCentrifugeNbtKeys.NBT_KEY_CENTRIFUGE_FLUID);
		nbt.remove(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS);
		ContainerType.FLUID.saveTo(provider, nbt, tanks);
		if (tanks.size() > 1) MultiFluidTankNbtCodec.writeToNBT(tanks, nbt, provider);
		result.set(DataComponents.BLOCK_ENTITY_DATA, CustomData.of(nbt));
	}

	private static FluidStack mergeIntoTank(IExtendedFluidTank tank, FluidStack stack) {
		FluidStack stored = tank.getFluid();
		if (!stored.isEmpty() && !FluidStack.isSameFluidSameComponents(stored, stack)) {
			return stack;
		}
		int moved = Math.min(Math.max(0, tank.getCapacity() - stored.getAmount()), stack.getAmount());
		if (moved == 0) {
			return stack;
		}
		tank.setStack(stack.copyWithAmount(stored.getAmount() + moved));
		return stack.copyWithAmount(stack.getAmount() - moved);
	}
}
