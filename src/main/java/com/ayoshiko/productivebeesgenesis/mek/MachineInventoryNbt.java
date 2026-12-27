package com.ayoshiko.productivebeesgenesis.mek;

import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.inventory.TieredInputSlot;
import com.ayoshiko.productivebeesgenesis.mixin.accessor.BasicInventorySlotAccessor;
import com.ayoshiko.productivebeesgenesis.util.DevLog;
import mekanism.api.DataHandlerUtils;
import mekanism.api.NBTConstants;
import mekanism.api.inventory.IInventorySlot;
import mekanism.common.inventory.slot.EnergyInventorySlot;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One atomic inventory snapshot for placement, chunk loading and crafting on Forge 1.20.1. */
public final class MachineInventoryNbt {
	private static final String OUTPUTS = MekCentrifugeNbtKeys.NBT_KEY_DROP_OUTPUT_SLOTS;
	private static final String ENERGY = MekCentrifugeNbtKeys.NBT_KEY_DROP_ENERGY_SLOT;
	private static final String INPUT = MekCentrifugeNbtKeys.NBT_KEY_DROP_INPUT_SLOT;
	private static final String CAGE_IN = "productivebeesgenesis_drop_cage_in_slot";
	private static final String CAGE_OUT = "productivebeesgenesis_drop_cage_out_slot";
	private static final String GENE_TREAT = "productivebeesgenesis_drop_gene_treat_slot";
	private static final Set<String> DROP_KEYS = Set.of(OUTPUTS, ENERGY, INPUT, CAGE_IN, CAGE_OUT, GENE_TREAT);
	private static final String HELD = "productivebeesgenesis_retained_inventory";
	private CompoundTag retained;

	public interface Owner {
		MachineInventoryNbt machineInventory();
	}

	public static boolean blocked(Object host) {
		return host instanceof Owner owner && owner.machineInventory() != null && owner.machineInventory().blocked();
	}

	/** Auxiliary slots have no other settlement lock. Output slots combine this check with their own receipts. */
	public static void guardSlot(Owner owner, IInventorySlot slot) {
		TieredInputSlot guarded = (TieredInputSlot) slot;
		BooleanSupplier available = () -> !blocked(owner);
		guarded.productivebeesgenesis$setOutputExtractionAllowed(available);
		guarded.productivebeesgenesis$setOutputInsertionAllowed(available);
	}

	public boolean blocked() {
		return retained != null;
	}

	private static boolean dropKey(String key) {
		return key.startsWith("productivebeesgenesis_drop_");
	}

	private static boolean hasDrops(CompoundTag data) {
		return data.getAllKeys().stream().anyMatch(MachineInventoryNbt::dropKey);
	}

	public static void removeDrops(CompoundTag data) {
		DROP_KEYS.forEach(data::remove);
	}

	/** No partial writes. Even a late duplicate or unknown entry invalidates the entire snapshot. */
	@Nullable
	public static ItemStack[] decode(TileEntityMekanism tile, CompoundTag data) {
		if (data.contains(HELD)) return null;
		var slots = tile.getInventorySlots(null);
		ItemStack[] result = new ItemStack[slots.size()];
		Arrays.fill(result, ItemStack.EMPTY);
		boolean nativeInventory = data.contains(NBTConstants.ITEMS);
		try {
			if (nativeInventory) {
				if (!(data.get(NBTConstants.ITEMS) instanceof ListTag entries) || entries.size() > slots.size()) return null;
				for (Tag raw : entries) {
					if (!(raw instanceof CompoundTag record)) return null;
					int index = MekSavedSlot.index(record);
					if (index < 0 || index >= result.length || !result[index].isEmpty()) return null;
					ItemStack stack = MekSavedSlot.readItem(record);
					if (stack == null) return null;
					result[index] = stack;
				}
			}
			if (hasDrops(data) && !decodeDrops(tile, data, nativeInventory, slots, result)) return null;
		} catch (RuntimeException | LinkageError failure) {
			DevLog.warn("nbt_serialize", "机器 {} 无法还原槽位，保留原始库存: {}", tile.getBlockPos(), failure.toString());
			return null;
		}
		return result;
	}

	private static boolean decodeDrops(TileEntityMekanism tile, CompoundTag data, boolean nativeInventory,
			List<IInventorySlot> slots, ItemStack[] result) {
		for (String key : data.getAllKeys()) {
			if (dropKey(key) && !DROP_KEYS.contains(key)) return false;
		}
		List<? extends IInventorySlot> outputs;
		if (tile instanceof TileEntityMekApiary hive) {
			if (data.contains(INPUT) || !readDrop(data.get(CAGE_IN), slots.indexOf(hive.getCageInSlot()), nativeInventory, result)
					|| !readDrop(data.get(CAGE_OUT), slots.indexOf(hive.getCageOutSlot()), nativeInventory, result)
					|| !readDrop(data.get(GENE_TREAT), slots.indexOf(hive.getGeneTreatSlot()), nativeInventory, result)
					|| !readDrop(data.get(ENERGY), slots.indexOf(hive.getEnergySlot()), nativeInventory, result)) return false;
			outputs = hive.getOutputSlots();
		} else if (tile instanceof TileEntityMekCentrifuge centrifuge) {
			if (data.contains(CAGE_IN) || data.contains(CAGE_OUT) || data.contains(GENE_TREAT)
					|| !readDrop(data.get(INPUT), slots.indexOf(centrifuge.inputSlot(0)), nativeInventory, result)) return false;
			var energy = slots.stream().filter(EnergyInventorySlot.class::isInstance).findFirst();
			if (energy.isEmpty() || !readDrop(data.get(ENERGY), slots.indexOf(energy.get()), nativeInventory, result)) return false;
			outputs = List.of(centrifuge.primaryOutputSlot(0), centrifuge.secondaryOutputSlot(0), centrifuge.tertiaryOutputSlot(0));
		} else {
			return false;
		}
		if (!data.contains(OUTPUTS)) return true;
		if (!(data.get(OUTPUTS) instanceof ListTag saved) || saved.size() > outputs.size()) return false;
		for (int index = 0; index < saved.size(); index++) {
			if (!readDrop(saved.get(index), slots.indexOf(outputs.get(index)), nativeInventory, result)) return false;
		}
		return true;
	}

	private static boolean readDrop(Tag raw, int index, boolean nativeInventory, ItemStack[] result) {
		if (raw == null) return true;
		if (index < 0 || !(raw instanceof CompoundTag saved) || saved.contains(NBTConstants.SLOT)) return false;
		ItemStack stack = saved.isEmpty() ? ItemStack.EMPTY : MekSavedSlot.readItem(saved);
		if (stack == null) return false;
		if (nativeInventory) return ItemStack.matches(result[index], stack);
		result[index] = stack;
		return true;
	}

	public static void apply(TileEntityMekanism tile, ItemStack[] inventory) {
		var slots = tile.getInventorySlots(null);
		for (int i = 0; i < slots.size(); i++) {
			IInventorySlot slot = slots.get(i);
			if (!slot.isEmpty() || !inventory[i].isEmpty()) {
				((BasicInventorySlotAccessor) slot).productivebeesgenesis$setStackUnchecked(inventory[i]);
			}
		}
	}

	/** Forge constructs a ResourceLocation before returning EMPTY for an unknown fluid. A malformed id
	 * must reach the machine's fluid recovery path instead of throwing inside Mekanism's parent load. */
	private static CompoundTag forParentLoad(CompoundTag source) {
		if (!(source.get(NBTConstants.FLUID_TANKS) instanceof ListTag entries)
				|| entries.getElementType() != Tag.TAG_COMPOUND) return source;
		for (Tag value : entries) {
			var stored = ((CompoundTag) value).getCompound(NBTConstants.STORED);
			if (stored.contains("FluidName", Tag.TAG_STRING)
					&& !ResourceLocation.isValidResourceLocation(stored.getString("FluidName"))) {
				CompoundTag safe = source.copy();
				safe.remove(NBTConstants.FLUID_TANKS);
				return safe;
			}
		}
		return source;
	}

	/** Mekanism narrows both indices and Count to bytes. Keep its normal component load, but own Items. */
	public void load(TileEntityMekanism tile, CompoundTag source, Consumer<CompoundTag> parentLoad) {
		source = forParentLoad(source);
		if (!source.contains(NBTConstants.ITEMS) && !source.contains(HELD) && !hasDrops(source)) {
			parentLoad.accept(source);
			return;
		}
		ItemStack[] inventory = decode(tile, source);
		CompoundTag other = new CompoundTag();
		CompoundTag invalid = inventory == null ? new CompoundTag() : null;
		for (String key : source.getAllKeys()) {
			if (key.equals(NBTConstants.ITEMS) || dropKey(key) || key.equals(HELD)) {
				if (invalid != null) invalid.put(key, source.get(key).copy());
			} else {
				other.put(key, source.get(key));
			}
		}
		parentLoad.accept(other);
		retained = invalid;
		if (inventory == null) {
			// Do not materialize a prefix of a corrupt inventory or let it satisfy an output receipt.
			inventory = new ItemStack[tile.getInventorySlots(null).size()];
			Arrays.fill(inventory, ItemStack.EMPTY);
		}
		apply(tile, inventory);
	}

	/** Keep the original keys readable when missing items become available again on a future load. */
	public void save(TileEntityMekanism tile, CompoundTag destination) {
		var slots = tile.getInventorySlots(null);
		if (retained != null) {
			removeDrops(destination);
			destination.remove(NBTConstants.ITEMS);
			if (slots.stream().allMatch(IInventorySlot::isEmpty)) {
				destination.merge(retained);
			} else {
				// A foreign writer may still fill a live slot. Never overwrite either owner.
				destination.put(HELD, retained.copy());
				destination.put(NBTConstants.ITEMS, encode(slots));
			}
		} else if (slots.size() > 128 && destination.contains(NBTConstants.ITEMS)) {
			destination.put(NBTConstants.ITEMS, encode(slots));
		}
	}

	public static ListTag encode(List<IInventorySlot> slots) {
		if (slots.size() <= 128) return DataHandlerUtils.writeContainers(slots);
		ListTag entries = new ListTag();
		for (int i = 0; i < slots.size(); i++) {
			CompoundTag record = slots.get(i).serializeNBT();
			if (record.isEmpty()) continue;
			if (i > Byte.MAX_VALUE) record.putInt(NBTConstants.SLOT, i);
			else record.putByte(NBTConstants.SLOT, (byte) i);
			entries.add(record);
		}
		return entries;
	}
}
