package com.ayoshiko.productivebeesgenesis.recipe;

import com.ayoshiko.productivebeesgenesis.mek.MekSavedSlot;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext;
import com.ayoshiko.productivebeesgenesis.mixin.accessor.BasicInventorySlotAccessor;
import mekanism.api.DataHandlerUtils;
import mekanism.api.NBTConstants;
import mekanism.api.inventory.IInventorySlot;
import mekanism.common.inventory.slot.EnergyInventorySlot;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.EntityBlock;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;

/** Uses each target tile's real slot layout without attaching it to a level. */
final class LegacyMachineInventory {
    private LegacyMachineInventory() {
    }

    static TileEntityMekanism tile(ItemStack item) {
        if (!(item.getItem() instanceof BlockItem blockItem) || !(blockItem.getBlock() instanceof EntityBlock block)) return null;
        if (!(block.newBlockEntity(BlockPos.ZERO, blockItem.getBlock().defaultBlockState()) instanceof TileEntityMekanism tile)) return null;
        return tile;
    }

    private static TileEntityMekanism readTile(ItemStack item) {
        TileEntityMekanism tile = tile(item);
        CompoundTag data = item.getTagElement("BlockEntityTag");
        if (data == null) {
            return item.getTag() != null && item.getTag().contains("BlockEntityTag") ? null : tile;
        }
        if (tile == null || !data.contains(NBTConstants.ITEMS)) return tile;
        if (!(data.get(NBTConstants.ITEMS) instanceof ListTag entries)
                || !entries.isEmpty() && entries.getElementType() != Tag.TAG_COMPOUND) return null;

        // MEK silently skips out-of-range slots and overwrites duplicate indices on world load.
        // A crafting preview must reject either case before the original item can be consumed.
        var slots = tile.getInventorySlots(null);
        boolean[] occupied = new boolean[slots.size()];
        for (Tag entry : entries) {
            CompoundTag record = (CompoundTag) entry;
            int index = MekSavedSlot.index(record);
            if (index < 0 || index >= slots.size() || occupied[index]) return null;
            occupied[index] = true;
            ItemStack stack = MekSavedSlot.readItem(record);
            if (stack == null) return null;
            ((BasicInventorySlotAccessor) slots.get(index)).productivebeesgenesis$setStackUnchecked(stack);
        }
        return tile;
    }

    static List<IInventorySlot> read(ItemStack item) {
        TileEntityMekanism tile = readTile(item);
        return tile == null ? null : tile.getInventorySlots(null);
    }

    static List<IInventorySlot> emptyTarget(ItemStack item) {
        TileEntityMekanism tile = tile(item);
        return tile == null ? null : tile.getInventorySlots(null);
    }

    static void write(ItemStack item, List<IInventorySlot> slots) {
        item.getOrCreateTagElement("BlockEntityTag").put(NBTConstants.ITEMS, DataHandlerUtils.writeContainers(slots));
    }

    static boolean transferCentrifuge(List<ItemStack> inputs, ItemStack result) {
        TileEntityMekanism target = tile(result);
        if (!(target instanceof PbRecipeContext context)) return false;
        List<List<IInventorySlot>> targetGroups = centrifugeSlots(target, context);
        for (ItemStack input : inputs) {
            TileEntityMekanism source = readTile(input);
            if (!(source instanceof PbRecipeContext sourceContext)) return false;
            List<List<IInventorySlot>> sourceGroups = centrifugeSlots(source, sourceContext);
            for (int group = 0; group < sourceGroups.size(); group++) {
                if (!transferGroup(sourceGroups.get(group), targetGroups.get(group))) return false;
            }
        }
        write(result, target.getInventorySlots(null));
        return true;
    }

    private static List<List<IInventorySlot>> centrifugeSlots(TileEntityMekanism tile, PbRecipeContext context) {
        int size = context.processes();
        return List.of(processes(size, context::inputSlot), processes(size, context::primaryOutputSlot),
                processes(size, context::secondaryOutputSlot), processes(size, context::tertiaryOutputSlot),
                tile.getInventorySlots(null).stream().filter(EnergyInventorySlot.class::isInstance).toList());
    }

    private static List<IInventorySlot> processes(int size, IntFunction<IInventorySlot> slot) {
        List<IInventorySlot> result = new ArrayList<>(size);
        for (int lane = 0; lane < size; lane++) result.add(slot.apply(lane));
        return result;
    }

    private static boolean transferGroup(List<IInventorySlot> sources, List<IInventorySlot> targets) {
        for (int lane = 0; lane < sources.size(); lane++) {
            IInventorySlot source = sources.get(lane);
            if (source == null || source.isEmpty()) continue;
            ItemStack remaining = source.getStack();
            if (lane < targets.size() && targets.get(lane) != null) {
                remaining = ApiaryCraftingInventoryTransfer.mergeIntoSlot(targets.get(lane), remaining);
            }
            for (int index = 0; index < targets.size() && !remaining.isEmpty(); index++) {
                if (index != lane && targets.get(index) != null) {
                    remaining = ApiaryCraftingInventoryTransfer.mergeIntoSlot(targets.get(index), remaining);
                }
            }
            if (!remaining.isEmpty()) return false;
        }
        return true;
    }
}
