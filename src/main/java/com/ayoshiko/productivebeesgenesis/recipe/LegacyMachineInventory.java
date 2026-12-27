package com.ayoshiko.productivebeesgenesis.recipe;

import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeNbtKeys;
import com.ayoshiko.productivebeesgenesis.mek.MekSavedSlot;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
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
import java.util.Set;
import java.util.function.IntFunction;

/** Uses each target tile's real slot layout without attaching it to a level. */
final class LegacyMachineInventory {
    private static final String OUTPUTS = MekCentrifugeNbtKeys.NBT_KEY_DROP_OUTPUT_SLOTS;
    private static final String ENERGY = MekCentrifugeNbtKeys.NBT_KEY_DROP_ENERGY_SLOT;
    private static final String INPUT = MekCentrifugeNbtKeys.NBT_KEY_DROP_INPUT_SLOT;
    private static final String CAGE_IN = "productivebeesgenesis_drop_cage_in_slot";
    private static final String CAGE_OUT = "productivebeesgenesis_drop_cage_out_slot";
    private static final String GENE_TREAT = "productivebeesgenesis_drop_gene_treat_slot";
    private static final Set<String> DROP_KEYS = Set.of(OUTPUTS, ENERGY, INPUT, CAGE_IN, CAGE_OUT, GENE_TREAT);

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
        if (tile == null) return null;
        boolean nativeInventory = data.contains(NBTConstants.ITEMS);
        if (nativeInventory && !readNative(tile, data)) return null;
        if (DROP_KEYS.stream().anyMatch(data::contains) && !readDropSlots(tile, data, nativeInventory)) return null;
        return tile;
    }

    private static boolean readNative(TileEntityMekanism tile, CompoundTag data) {
        if (!(data.get(NBTConstants.ITEMS) instanceof ListTag entries)
                || !entries.isEmpty() && entries.getElementType() != Tag.TAG_COMPOUND) return false;

        // MEK silently skips out-of-range slots and overwrites duplicate indices on world load.
        // A crafting preview must reject either case before the original item can be consumed.
        var slots = tile.getInventorySlots(null);
        boolean[] occupied = new boolean[slots.size()];
        for (Tag entry : entries) {
            CompoundTag record = (CompoundTag) entry;
            int index = MekSavedSlot.index(record);
            if (index < 0 || index >= slots.size() || occupied[index]) return false;
            occupied[index] = true;
            ItemStack stack = MekSavedSlot.readItem(record);
            if (stack == null) return false;
            ((BasicInventorySlotAccessor) slots.get(index)).productivebeesgenesis$setStackUnchecked(stack);
        }
        return true;
    }

    /** Older saveCustomDataForItem snapshots used purpose-specific slots, sometimes alongside Mekanism Items. */
    private static boolean readDropSlots(TileEntityMekanism tile, CompoundTag data, boolean nativeInventory) {
        List<? extends IInventorySlot> outputs;
        if (tile instanceof TileEntityMekApiary hive) {
            if (data.contains(INPUT) || !readDrop(data.get(CAGE_IN), hive.getCageInSlot(), nativeInventory)
                    || !readDrop(data.get(CAGE_OUT), hive.getCageOutSlot(), nativeInventory)
                    || !readDrop(data.get(GENE_TREAT), hive.getGeneTreatSlot(), nativeInventory)
                    || !readDrop(data.get(ENERGY), hive.getEnergySlot(), nativeInventory)) return false;
            outputs = hive.getOutputSlots();
        } else if (tile instanceof TileEntityMekCentrifuge centrifuge) {
            if (data.contains(CAGE_IN) || data.contains(CAGE_OUT) || data.contains(GENE_TREAT)
                    || !readDrop(data.get(INPUT), centrifuge.inputSlot(0), nativeInventory)) return false;
            var energy = tile.getInventorySlots(null).stream().filter(EnergyInventorySlot.class::isInstance).findFirst();
            if (energy.isEmpty() || !readDrop(data.get(ENERGY), energy.get(), nativeInventory)) return false;
            outputs = List.of(centrifuge.primaryOutputSlot(0), centrifuge.secondaryOutputSlot(0), centrifuge.tertiaryOutputSlot(0));
        } else {
            return false;
        }
        if (!data.contains(OUTPUTS)) return true;
        if (!(data.get(OUTPUTS) instanceof ListTag saved) || saved.size() > outputs.size()) return false;
        for (int index = 0; index < saved.size(); index++) {
            if (!readDrop(saved.get(index), outputs.get(index), nativeInventory)) return false;
        }
        return true;
    }

    private static boolean readDrop(Tag raw, IInventorySlot destination, boolean nativeInventory) {
        if (raw == null) return true;
        if (!(raw instanceof CompoundTag saved)) return false;
        var stack = saved.isEmpty() ? ItemStack.EMPTY : MekSavedSlot.readItem(saved);
        if (stack == null) return false;
        if (nativeInventory) return ItemStack.matches(destination.getStack(), stack);
        ((BasicInventorySlotAccessor) destination).productivebeesgenesis$setStackUnchecked(stack);
        return true;
    }

    /** The new slot layout is now authoritative. An old positional copy would overwrite it on placement. */
    static void removeTransferredDropSlots(ItemStack result) {
        CompoundTag data = result.getTagElement("BlockEntityTag");
        if (data != null) DROP_KEYS.forEach(data::remove);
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
