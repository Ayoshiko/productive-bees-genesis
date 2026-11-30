package com.ayoshiko.productivebeesgenesis.port;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable cache snapshots and native item tag comparisons on Minecraft 1.20.1. */
public final class NbtStacks {
    private NbtStacks() {}
    public static CompoundTag snapshot(ItemStack stack) {
        return stack.hasTag() ? stack.getTag().copy() : new CompoundTag();
    }
    public static int hash(ItemStack stack) {
        return 31 * stack.getItem().hashCode() + Objects.hashCode(stack.getTag());
    }
    public static int size(ItemStack stack) {
        return stack.hasTag() ? stack.getTag().size() : 0;
    }
    public static boolean hasOnlyBeeType(ItemStack stack) {
        if (!stack.hasTag() || stack.getTag().size() != 1) return false;
        CompoundTag entity = stack.getTagElement("EntityTag");
        return entity != null && entity.size() == 1 && entity.contains("type", 8);
    }

    /** Keeps first-seen order and checks capabilities after matching item and NBT hashes. */
    public static final class DistinctTemplates {
        private final Map<Integer, List<ItemStack>> byHash = new HashMap<>();
        private final List<ItemStack> stacks = new ArrayList<>();

        public void add(ItemStack candidate) {
            if (candidate.isEmpty()) return;
            List<ItemStack> bucket = byHash.computeIfAbsent(hash(candidate), ignored -> new ArrayList<>());
            for (ItemStack existing : bucket) {
                if (ItemStack.isSameItemSameTags(existing, candidate)) return;
            }
            ItemStack copy = candidate.copyWithCount(1);
            bucket.add(copy);
            stacks.add(copy);
        }

        public List<ItemStack> snapshot() {
            return List.copyOf(stacks);
        }
    }
}
