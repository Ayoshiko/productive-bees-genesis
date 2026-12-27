package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.ICustomDataPersistable;
import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.IFactoryPbDelegateAccess;
import com.ayoshiko.productivebeesgenesis.mek.IMekCentrifugeTile;
import com.ayoshiko.productivebeesgenesis.mek.MachineInventoryNbt;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeNbtKeys;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.mixin.accessor.BasicInventorySlotAccessor;
import com.google.gson.JsonArray;
import com.mojang.authlib.GameProfile;
import cy.jdkdigital.productivebees.init.ModFluids;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import mekanism.api.Action;
import mekanism.api.AutomationType;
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
import net.minecraftforge.fluids.FluidStack;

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
		for (var block : List.of(ModBlocks.MEK_CENTRIFUGE.get(), ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get())) {
			verifyLegacyWorkAndFluid(level, player, block);
			verifyMalformedCentrifugeFluid(block);
		}
		verifySingleFactoryFluid(level, player);
		verifyInvalidNativeHoney(level);
		checks.add("Legacy drop-only and matching duplicate inventories survive apiary and centrifuge crafting and reload, conflicting or malformed copies stay unconsumed");
		checks.add("Real apiary and centrifuge BlockItem.place, pickaxe drops and replacement preserve 513 tagged items from native and drop-only inventories");
		checks.add("Malformed or missing machine cargo blocks placement, upgrading and local delivery, retains raw snapshots and recovers on a valid load");
		checks.add("Real placement and repacking bind legacy paid progress to the saved input only and restore tagged 307 mB without synthetic default tank records");
		checks.add("Legacy paid progress survives two saves with missing cargo and rebinds only the original tagged input after repair and crafting");
		checks.add("Single-tank factory custom items preserve tagged 307 mB across placement and retain exactly 246 mB after a 61 mB drain");
		checks.add("Malformed native honey and invalid centrifuge fluid ids stay isolated across retries and repacking, and intact data restores normal access");
	}

	private static void verifySingleFactoryFluid(ServerLevel level, FakePlayer player) {
		var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
		boolean previous = mode.get();
		try {
			mode.set(false);
			var block = ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get();
			var source = machine(block);
			var honey = new FluidStack(ModFluids.HONEY.get(), 307);
			honey.getOrCreateTag().putString("variant", "single");
			check(source.getFluidTanks(null).size() == 1, "Not a single-tank factory");
			source.getFluidTanks(null).get(0).setStack(honey.copy());
			var data = ((ICustomDataPersistable) source).saveCustomDataForItem(level.registryAccess());
			var item = new ItemStack(block);
			item.addTagElement("BlockEntityTag", data);
			check(place(player, item) && item.isEmpty(), "Single-tank factory item was not placed");
			var placed = (TileEntityMekanism) level.getBlockEntity(POS);
			var tank = placed.getFluidTanks(null).get(0);
			check(honey.isFluidStackIdentical(tank.getFluid())
					&& new FluidStack(honey, 61).isFluidStackIdentical(tank.extract(61, Action.EXECUTE, AutomationType.EXTERNAL)),
					"Single-tank factory custom item lost tagged fluid");
			var reloaded = unpack(pack(placed));
			check(!((PbRecipeContext) reloaded).hasUnresolvedInput()
					&& new FluidStack(honey, 246).isFluidStackIdentical(reloaded.getFluidTanks(null).get(0).getFluid()),
					"Repacking the factory replayed a drained amount");
		} finally {
			mode.set(previous);
			level.removeBlock(POS, false);
		}
	}

	private static void verifyInvalidNativeHoney(ServerLevel level) {
		var block = ModBlocks.MEK_APIARY.get();
		var source = (TileEntityMekApiary) machine(block);
		var honey = new FluidStack(ModFluids.HONEY.get(), 311);
		honey.getOrCreateTag().putString("variant", "verified");
		source.getFluidTank().setStack(honey.copy());
		var good = pack(source).getTagElement("BlockEntityTag");
		var custom = "productivebeesgenesis_apiary_fluid";
		for (var mutation : List.of("wide", "duplicate", "metadata", "type", "wrong_fluid", "missing", "invalid_id", "empty")) {
			var bad = good.copy();
			var entries = bad.getList(NBTConstants.FLUID_TANKS, Tag.TAG_COMPOUND);
			var entry = entries.getCompound(0);
			var stored = entry.getCompound(NBTConstants.STORED);
			switch (mutation) {
				case "wide" -> entry.putInt(NBTConstants.TANK, 256);
				case "duplicate" -> entries.add(entry.copy());
				case "metadata" -> entry.putInt("future", 2);
				case "type" -> stored.putLong("Amount", 311L);
				case "wrong_fluid" -> stored.putString("FluidName", "minecraft:water");
				case "missing" -> stored.putString("FluidName", "pbg_fixture:missing_fluid");
				case "invalid_id" -> stored.putString("FluidName", "invalid fluid id");
				case "empty" -> entries.clear();
			}
			if (mutation.equals("wide") || mutation.equals("missing") || mutation.equals("wrong_fluid")) bad.remove(custom);
			try {
				level.setBlockAndUpdate(POS, block.defaultBlockState());
				var live = (TileEntityMekApiary) level.getBlockEntity(POS);
				live.load(bad.copy());
				live.retryOutputData();
				for (var tile : List.of(live, (TileEntityMekApiary) unpack(pack(live)))) {
					check(tile.hasInvalidFluidData() && tile.getUpgradeData() == null
							&& tile.getFluidTank().extract(1, Action.EXECUTE, AutomationType.EXTERNAL).isEmpty(),
							"Unverified honey became available: " + mutation);
					for (var snapshot : List.of(tile.saveWithoutMetadata(), tile.saveCustomDataForItem(level.registryAccess()))) {
						check(bad.get(NBTConstants.FLUID_TANKS).equals(snapshot.get(NBTConstants.FLUID_TANKS))
								&& Objects.equals(bad.get(custom), snapshot.get(custom)), "Lost honey evidence: " + mutation);
					}
				}
				live.load(good.copy());
				check(!live.hasInvalidFluidData() && honey.isFluidStackIdentical(live.getFluidTank()
						.extract(311, Action.EXECUTE, AutomationType.EXTERNAL)), "Repaired honey remained blocked: " + mutation);
			} finally {
				level.removeBlock(POS, false);
			}
		}
	}

	private static void verifyMalformedCentrifugeFluid(Block block) {
		var source = machine(block);
		var honey = new FluidStack(ModFluids.HONEY.get(), 127);
		source.getFluidTanks(null).get(0).setStack(honey.copy());
		var good = pack(source);
		var broken = good.copy();
		var raw = broken.getTagElement("BlockEntityTag").getList(NBTConstants.FLUID_TANKS, Tag.TAG_COMPOUND);
		raw.getCompound(0).getCompound(NBTConstants.STORED).putString("FluidName", "invalid fluid id");
		var tile = unpack(broken);
		check(((PbRecipeContext) tile).hasUnresolvedInput()
				&& raw.equals(pack(tile).getTagElement("BlockEntityTag").get(NBTConstants.FLUID_TANKS)),
				"Malformed fluid name escaped recovery on " + block);
		tile.load(good.getTagElement("BlockEntityTag").copy());
		check(!((PbRecipeContext) tile).hasUnresolvedInput() && honey.isFluidStackIdentical(tile.getFluidTanks(null).get(0).getFluid()),
				"Repaired centrifuge fluid remained blocked on " + block);
	}

	private static void verifyLegacyWorkAndFluid(ServerLevel level, FakePlayer player, Block block) {
		var original = machine(block);
		var input = new ItemStack(Items.GOLD_INGOT, 159);
		input.getOrCreateTag().putString("variant", "saved");
		var other = input.copy();
		other.getOrCreateTag().putString("variant", "new");
		var honey = new FluidStack(ModFluids.HONEY.get(), 307);
		honey.getOrCreateTag().putString("variant", "saved");
		original.getFluidTanks(null).get(0).setStack(honey.copy());
		((BasicInventorySlotAccessor) ((PbRecipeContext) original).inputSlot(0)).productivebeesgenesis$setStackUnchecked(input.copy());
		var data = ((ICustomDataPersistable) original).saveCustomDataForItem(level.registryAccess());
		data.remove("productivebeesgenesis_pb_paid_work");
		data.putIntArray("productivebeesgenesis_pb_progress", new int[]{17});
		data.putIntArray("productivebeesgenesis_pb_processing_time", new int[]{89});
		check(!data.contains(NBTConstants.REDSTONE) && !data.contains(NBTConstants.FLUID_TANKS), "Expected a legacy custom-only save");
		var held = new ItemStack(block);
		held.addTagElement("BlockEntityTag", data.copy());
		var repaired = recoverLegacyInput(held.copy());
		var upgrade = recipe(level, block == ModBlocks.MEK_CENTRIFUGE.get() ? "basic/mek_centrifuge" : "advanced/mek_centrifuge");
		var upgraded = unpack(craft(level, upgrade, repaired, true));
		try {
			check(place(player, held) && held.isEmpty(), "Cannot place legacy work on " + block);
			var placed = (TileEntityMekanism) level.getBlockEntity(POS);
			for (var tile : List.of(placed, unpack(pack(placed)), unpack(repaired), upgraded, unpack(pack(upgraded)))) {
				var context = (PbRecipeContext) tile;
				var processor = tile instanceof TileEntityMekCentrifuge base ? base.productivebeesgenesis$getPbProcessor()
						: ((IFactoryPbDelegateAccess) tile).productivebeesgenesis$getPbProcessor();
				var saved = tile.saveWithoutMetadata();
				check(ItemStack.matches(input, context.inputSlot(0).getStack()) && processor.hasRetainedInput(input)
						&& !processor.hasRetainedInput(other) && saved.getIntArray("productivebeesgenesis_pb_progress")[0] == 17
						&& saved.getIntArray("productivebeesgenesis_pb_processing_time")[0] == 89,
						"Legacy progress did not match the saved input on " + tile.getBlockState());
				check(!context.hasUnresolvedInput() && honey.isFluidStackIdentical(context.fluidOutputTank().getFluid())
						&& tile.getFluidTanks(null).stream().mapToInt(tank -> tank.getFluidAmount()).sum() == 307,
						"Default tank data shadowed legacy fluid on " + block);
			}
		} finally {
			level.removeBlock(POS, false);
		}
	}

	private static ItemStack recoverLegacyInput(ItemStack item) {
		var input = legacyInput(item);
		var original = input.copy();
		input.putString("id", "pbg_fixture:missing_ingredient");
		for (int pass = 0; pass < 2; pass++) {
			var pending = unpack(item);
			check(MachineInventoryNbt.blocked(pending) && ((PbRecipeContext) pending).inputSlot(0).isEmpty(),
					"Missing legacy input became usable on pass " + pass);
			item = pack(pending);
			check(legacyInput(item).equals(input) && !item.getTagElement("BlockEntityTag").contains("productivebeesgenesis_pb_paid_work"),
					"Missing legacy input was rebound to an empty slot on pass " + pass);
		}
		legacyInput(item).putString("id", original.getString("id"));
		check(original.equals(legacyInput(item)), "Repair changed saved input identity or quantity");
		return item;
	}

	private static CompoundTag legacyInput(ItemStack item) {
		var data = item.getTagElement("BlockEntityTag");
		var record = data.contains(NBTConstants.ITEMS) ? data.getList(NBTConstants.ITEMS, Tag.TAG_COMPOUND).getCompound(0)
				: data.getCompound(MekCentrifugeNbtKeys.NBT_KEY_DROP_INPUT_SLOT);
		return record.getCompound(NBTConstants.ITEM);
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
			var offered = new ItemStack(Items.GOLD_INGOT, 7);
			check(ItemStack.matches(offered, slots(tile).get(0).insertItem(offered.copy(), Action.EXECUTE, AutomationType.INTERNAL))
					&& slots(tile).get(0).isEmpty(), "Physical slot accepted cargo while the original owner was unknown");
			if (tile instanceof IMekCentrifugeTile centrifuge) {
				check(centrifuge.productivebeesgenesis$getInputSlotCount() == 0 && centrifuge.productivebeesgenesis$getInputSlot(0) == null,
						"Direct insertion remained available on a held machine");
			}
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
		if (tile instanceof IMekCentrifugeTile centrifuge) {
			check(centrifuge.productivebeesgenesis$getInputSlotCount() > 0 && centrifuge.productivebeesgenesis$getInputSlot(0) != null,
					"Repaired machine retained a stale input block");
		}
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
