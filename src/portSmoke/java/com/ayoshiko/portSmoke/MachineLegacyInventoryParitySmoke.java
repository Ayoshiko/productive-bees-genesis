package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.ICustomDataPersistable;
import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.IMekCentrifugeTile;
import com.ayoshiko.productivebeesgenesis.mek.MachineInventoryNbt;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeNbtKeys;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext;
import com.ayoshiko.productivebeesgenesis.mixin.accessor.BasicInventorySlotAccessor;
import com.google.gson.JsonArray;
import com.mojang.authlib.GameProfile;
import java.util.List;
import java.util.UUID;
import mekanism.api.NBTConstants;
import mekanism.api.inventory.IInventorySlot;
import mekanism.common.inventory.slot.EnergyInventorySlot;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.interfaces.ISideConfiguration;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayer;

import static com.ayoshiko.portSmoke.MachineCustodyParitySmoke.*;
import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** Check both original backup-only saves and block items with a redundant Mekanism inventory. */
final class MachineLegacyInventoryParitySmoke {
	private static final BlockPos POS = new BlockPos(3, 116, 3);
	private static final String OUTPUTS = MekCentrifugeNbtKeys.NBT_KEY_DROP_OUTPUT_SLOTS;

	private MachineLegacyInventoryParitySmoke() {}

	static void verify(ServerLevel level, JsonArray checks) {
		var player = new FakePlayer(level, new GameProfile(new UUID(0, 127), "[PBG_Legacy]"));
		player.moveTo(3.5, 116, 5.5);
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
			var wideNative = pack(tile);
			var nativeSlots = wideNative.getTagElement("BlockEntityTag").getList(NBTConstants.ITEMS, Tag.TAG_COMPOUND);
			for (var entry : nativeSlots) {
				var record = (CompoundTag) entry;
				if (!record.contains(NBTConstants.SIZE_OVERRIDE)) continue;
				record.remove(NBTConstants.SIZE_OVERRIDE);
				record.getCompound(NBTConstants.ITEM).putInt("Count", 513);
				record.putInt(NBTConstants.SLOT, record.getInt(NBTConstants.SLOT));
			}
			for (var input : List.of(legacy, duplicate, fullWidth, wideNative)) {
				verifyPlacement(level, player, input, slots);
				var result = craft(level, recipe, input, true);
				var nbt = result.getTagElement("BlockEntityTag");
				check(nbt.contains(NBTConstants.ITEMS, Tag.TAG_LIST)
						&& nbt.getAllKeys().stream().noneMatch(key -> key.startsWith("productivebeesgenesis_drop_")),
						"Stale drop slots would overwrite the upgraded inventory");
				verifyCargo(unpack(pack(unpack(result))), slots);
			}
			var conflict = duplicate.copy();
			firstOutput(conflict).putInt(NBTConstants.SIZE_OVERRIDE, 257);
			var malformed = legacy.copy();
			firstOutput(malformed).getCompound(NBTConstants.ITEM).putString("tag", "broken");
			var overflow = legacy.copy();
			overflow.getTagElement("BlockEntityTag").getList(OUTPUTS, Tag.TAG_COMPOUND).add(firstOutput(legacy).copy());
			var repeated = pack(tile);
			var records = repeated.getTagElement("BlockEntityTag").getList(NBTConstants.ITEMS, Tag.TAG_COMPOUND);
			records.add(records.getCompound(0).copy());
			var unavailable = pack(tile);
			unavailable.getTagElement("BlockEntityTag").getList(NBTConstants.ITEMS, Tag.TAG_COMPOUND)
					.getCompound(3).getCompound(NBTConstants.ITEM).putString("id", "pbg_fixture:missing_item");
			var unknown = legacy.copy();
			unknown.getTagElement("BlockEntityTag").put("productivebeesgenesis_drop_future_slot", firstOutput(legacy).copy());
			for (var bad : List.of(conflict, malformed, overflow, repeated, unavailable, unknown)) {
				craft(level, recipe, bad, false);
				verifyRejected(level, player, bad, pack(tile), slots);
			}
		}
		checks.add("Legacy drop-only and matching duplicate inventories survive apiary and centrifuge crafting and reload, conflicting or malformed copies stay unconsumed");
		checks.add("Real apiary and centrifuge BlockItem.place, pickaxe drops and replacement preserve 513 tagged items from native and drop-only inventories");
		checks.add("Malformed or missing machine cargo blocks placement, upgrading and local delivery, retains raw snapshots and recovers on a valid load");
	}

	private static boolean place(FakePlayer player, ItemStack held) {
		player.setItemInHand(InteractionHand.MAIN_HAND, held);
		var hit = new BlockHitResult(Vec3.atCenterOf(POS), Direction.UP, POS, false);
		return ((BlockItem) held.getItem()).place(new BlockPlaceContext(player, InteractionHand.MAIN_HAND, held, hit)).consumesAction();
	}

	private static void verifyPlacement(ServerLevel level, FakePlayer player, ItemStack source, List<IInventorySlot> expected) {
		var held = ItemStack.of(source.save(new CompoundTag()));
		try {
			for (int pass = 0; pass < 2; pass++) {
				check(level.isEmptyBlock(POS) && place(player, held) && held.isEmpty(), "Legacy machine not placed on pass " + pass);
				var live = (TileEntityMekanism) level.getBlockEntity(POS);
				verifyCargo(live, expected);
				var drops = Block.getDrops(live.getBlockState(), level, POS, live, player, new ItemStack(Items.DIAMOND_PICKAXE));
				check(drops.size() == 1 && drops.get(0).is(source.getItem()) && drops.get(0).getCount() == 1,
						"Expected one packed machine on pass " + pass);
				held = ItemStack.of(drops.get(0).save(new CompoundTag()));
				check(held.getTagElement("BlockEntityTag").getAllKeys().stream().noneMatch(key -> key.startsWith("productivebeesgenesis_drop_")),
						"Redundant inventory retained after direct placement");
				level.removeBlock(POS, false);
			}
			verifyCargo(unpack(held), expected);
		} finally {
			level.removeBlock(POS, false);
		}
	}

	private static void verifyRejected(ServerLevel level, FakePlayer player, ItemStack source, ItemStack good, List<IInventorySlot> expected) {
		var held = source.copy();
		check(!place(player, held) && level.isEmptyBlock(POS) && ItemStack.matches(source, held), "Invalid machine consumed or placed");
		var original = source.getTagElement("BlockEntityTag");
		var tile = unpack(source);
		for (int pass = 0; pass < 2; pass++) {
			check(MachineInventoryNbt.blocked(tile) && !((PbRecipeContext) tile).canFunction()
					&& tile.getInventorySlots(null).stream().allMatch(IInventorySlot::isEmpty), "Invalid cargo materialized a partial inventory");
			if (tile instanceof TileEntityMekApiary hive) check(hive.getUpgradeData() == null, "Invalid hive upgraded");
			else check(!((IMekCentrifugeTile) tile).productivebeesgenesis$canUpgradeProduction(), "Invalid centrifuge upgraded");
			if (pass == 0) OutputCustody.of(tile).localItem(0).retainItem(new ItemStack(Items.EMERALD, 3), "receipt");
			((ISideConfiguration) tile).getEjector().tickServer();
			check(OutputCustody.of(tile).localItem(0).amount() == 3 && slots(tile).get(0).isEmpty(), "Receipt replayed against missing cargo");
			var repacked = pack(tile);
			var data = repacked.getTagElement("BlockEntityTag");
			for (String key : original.getAllKeys()) {
				if (key.startsWith("productivebeesgenesis_drop_") || key.equals(NBTConstants.ITEMS)) {
					check(original.get(key).equals(data.get(key)), "Raw cargo changed at " + key);
				}
			}
			tile = unpack(repacked);
		}
		tile.load(good.getTagElement("BlockEntityTag").copy());
		verifyCargo(tile, expected);
		check(OutputCustody.of(tile).requests().isEmpty(), "Repaired machine kept stale custody");
	}

	private static void verifyCargo(TileEntityMekanism tile, List<IInventorySlot> expected) {
		var after = slots(tile);
		check(!MachineInventoryNbt.blocked(tile)
				&& tile.getInventorySlots(null).stream().filter(slot -> !slot.isEmpty()).count() == expected.size(),
				"Legacy inventory was duplicated or truncated on " + tile.getBlockState());
		for (int i = 0; i < expected.size(); i++) {
			check(ItemStack.matches(expected.get(i).getStack(), after.get(i).getStack()), "Lost legacy slot " + i + " on " + tile.getBlockState());
		}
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
