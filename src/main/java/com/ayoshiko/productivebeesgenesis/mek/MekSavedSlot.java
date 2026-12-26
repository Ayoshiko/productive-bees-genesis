package com.ayoshiko.productivebeesgenesis.mek;

import mekanism.api.NBTConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/** Read the Forge 10.4 BasicInventorySlot format without losing an oversized count or silently dropping capabilities. */
public final class MekSavedSlot {
	private MekSavedSlot() {}

	/** Mekanism writes a byte, while expanded factory inventories also use an int. Never narrow a saved index. */
	public static int index(CompoundTag slot) {
		return index(slot, NBTConstants.SLOT);
	}

	public static int index(CompoundTag slot, String key) {
		if (!slot.contains(key, Tag.TAG_BYTE) && !slot.contains(key, Tag.TAG_INT)) {
			return -1;
		}
		return slot.getInt(key);
	}

	/** Null means the occupied record cannot be reconstructed. Empty slots are handled by the owner. */
	@Nullable
	public static ItemStack readItem(CompoundTag slot) {
		// The old port also looked for the lowercase key. Never choose between two different snapshots.
		boolean nativeKey = slot.contains(NBTConstants.ITEM);
		if (nativeKey == slot.contains("item")) return null;
		if (!(slot.get(nativeKey ? NBTConstants.ITEM : "item") instanceof CompoundTag saved)) return null;
		CompoundTag item = saved.copy();
		int override = 0;
		if (slot.contains(NBTConstants.SIZE_OVERRIDE)) {
			if (!slot.contains(NBTConstants.SIZE_OVERRIDE, Tag.TAG_INT)) return null;
			override = slot.getInt(NBTConstants.SIZE_OVERRIDE);
			if (override <= 0) return null;
			// The serialized vanilla Count is a signed byte and can wrap at 128 before the override is applied.
			item.putByte("Count", (byte) 1);
		}
		var stack = ItemStack.of(item);
		if (stack.isEmpty()) return null;
		if (override > 0) stack.setCount(override);
		if (saved.contains("ForgeCaps") && !saved.get("ForgeCaps").equals(stack.save(new CompoundTag()).get("ForgeCaps"))) {
			return null;
		}
		return stack;
	}
}
