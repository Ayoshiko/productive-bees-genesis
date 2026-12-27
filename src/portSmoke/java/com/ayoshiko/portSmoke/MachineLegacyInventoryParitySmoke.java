package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.ICustomDataPersistable;
import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeNbtKeys;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext;
import com.ayoshiko.productivebeesgenesis.mixin.accessor.BasicInventorySlotAccessor;
import com.google.gson.JsonArray;
import java.util.List;
import mekanism.api.NBTConstants;
import mekanism.api.inventory.IInventorySlot;
import mekanism.common.inventory.slot.EnergyInventorySlot;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import static com.ayoshiko.portSmoke.MachineCustodyParitySmoke.*;
import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** Check both original backup-only saves and block items with a redundant Mekanism inventory. */
final class MachineLegacyInventoryParitySmoke {
	private static final String OUTPUTS = MekCentrifugeNbtKeys.NBT_KEY_DROP_OUTPUT_SLOTS;

	private MachineLegacyInventoryParitySmoke() {}

	static void verify(ServerLevel level, JsonArray checks) {
		for (var block : List.of(ModBlocks.MEK_APIARY.get(), ModBlocks.MEK_CENTRIFUGE.get())) {
			var tile = machine(block);
			var recipe = recipe(level, tile instanceof TileEntityMekApiary ? "basic/mek_apiary" : "basic/mek_centrifuge");
			var slots = slots(tile);
			for (int i = 0; i < slots.size(); i++) {
				var cargo = new ItemStack(Items.DIAMOND, i == 0 ? 513 : i + 1);
				cargo.getOrCreateTag().putInt("legacy_slot", i);
				// Old contents may have lost their recipe or energy capability since they entered the slot.
				((BasicInventorySlotAccessor) slots.get(i)).productivebeesgenesis$setStackUnchecked(cargo);
			}
			var backup = ((ICustomDataPersistable) tile).saveCustomDataForItem(level.registryAccess());
			check(backup.contains(OUTPUTS, Tag.TAG_LIST) && !backup.contains(NBTConstants.ITEMS), "Expected independent drop slots");
			var legacy = new ItemStack(block);
			legacy.addTagElement("BlockEntityTag", backup.copy());
			var duplicate = pack(tile);
			duplicate.getTagElement("BlockEntityTag").merge(backup);
			var fullWidth = legacy.copy();
			var wide = firstOutput(fullWidth);
			wide.remove(NBTConstants.SIZE_OVERRIDE);
			wide.getCompound(NBTConstants.ITEM).putInt("Count", 513);
			for (var input : List.of(legacy, duplicate, fullWidth)) {
				var result = craft(level, recipe, input, true);
				var nbt = result.getTagElement("BlockEntityTag");
				check(nbt.contains(NBTConstants.ITEMS, Tag.TAG_LIST)
						&& nbt.getAllKeys().stream().noneMatch(key -> key.startsWith("productivebeesgenesis_drop_")),
						"Stale drop slots would overwrite the upgraded inventory");
				var restored = unpack(pack(unpack(result)));
				var after = slots(restored);
				check(restored.getInventorySlots(null).stream().filter(slot -> !slot.isEmpty()).count() == slots.size(),
						"Legacy inventory was duplicated or truncated on " + block);
				for (int i = 0; i < slots.size(); i++) {
					check(ItemStack.matches(slots.get(i).getStack(), after.get(i).getStack()), "Lost legacy slot " + i + " on " + block);
				}
			}
			var conflict = duplicate.copy();
			firstOutput(conflict).putInt(NBTConstants.SIZE_OVERRIDE, 257);
			craft(level, recipe, conflict, false);
			var malformed = legacy.copy();
			firstOutput(malformed).getCompound(NBTConstants.ITEM).putString("tag", "broken");
			craft(level, recipe, malformed, false);
			var overflow = legacy.copy();
			overflow.getTagElement("BlockEntityTag").getList(OUTPUTS, Tag.TAG_COMPOUND).add(firstOutput(legacy).copy());
			craft(level, recipe, overflow, false);
		}
		checks.add("Legacy drop-only and matching duplicate inventories survive apiary and centrifuge crafting and reload, conflicting or malformed copies stay unconsumed");
	}

	private static CompoundTag firstOutput(ItemStack stack) {
		return stack.getTagElement("BlockEntityTag").getList(OUTPUTS, Tag.TAG_COMPOUND).getCompound(0);
	}

	private static List<IInventorySlot> slots(TileEntityMekanism tile) {
		if (tile instanceof TileEntityMekApiary hive) {
			return List.of(hive.getOutputSlots().get(0), hive.getCageInSlot(), hive.getCageOutSlot(), hive.getGeneTreatSlot(), hive.getEnergySlot());
		}
		var centrifuge = (PbRecipeContext) tile;
		var energy = tile.getInventorySlots(null).stream().filter(EnergyInventorySlot.class::isInstance).findFirst().orElseThrow();
		return List.of(centrifuge.primaryOutputSlot(0), centrifuge.secondaryOutputSlot(0), centrifuge.tertiaryOutputSlot(0), centrifuge.inputSlot(0), energy);
	}
}
