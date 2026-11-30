package com.ayoshiko.productivebeesgenesis.port;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.Optional;

/** Uses the native Forge 1.20.1 NBT format for both standard and extended outputs. */
public final class ForgeNbt {

    private ForgeNbt() {
    }

    public static CompoundTag save(ItemStack stack, HolderLookup.Provider registries) {
        return stack.save(new CompoundTag());
    }

    public static CompoundTag save(FluidStack stack, HolderLookup.Provider registries) {
        return stack.writeToNBT(new CompoundTag());
    }

    public static Optional<ItemStack> readItem(Tag tag) {
        if (tag instanceof CompoundTag data) {
            ItemStack stack = ItemStack.of(data);
            if (!stack.isEmpty()) {
                return Optional.of(stack);
            }
        }
        return Optional.empty();
    }

    public static Optional<FluidStack> readFluid(Tag tag) {
        if (tag instanceof CompoundTag data) {
            FluidStack stack = FluidStack.loadFluidStackFromNBT(data);
            if (!stack.isEmpty()) {
                return Optional.of(stack);
            }
        }
        return Optional.empty();
    }

}
