package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.mek.IFactoryPbDelegateAccess;
import com.ayoshiko.productivebeesgenesis.mek.IMekCentrifugeTile;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugePbUpgradeHandler;
import com.ayoshiko.productivebeesgenesis.mek.MekCompatHooks;
import com.ayoshiko.productivebeesgenesis.mek.MultiFluidTankHostDelegate;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankHolder;
import com.ayoshiko.productivebeesgenesis.mixin.accessor.BasicInventorySlotAccessor;
import com.ayoshiko.productivebeesgenesis.recipe.ApiaryShapedRecipe;
import com.mojang.authlib.GameProfile;
import cy.jdkdigital.productivebees.init.ModFluids;
import cy.jdkdigital.productivebees.init.ModItems;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import mekanism.api.DataHandlerUtils;
import mekanism.api.NBTConstants;
import mekanism.common.inventory.slot.EnergyInventorySlot;
import mekanism.common.registries.MekanismItems;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.interfaces.IRedstoneControl.RedstoneControl;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler.FluidAction;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

/** Real Forge interactions and fluid identities in the isolated dedicated-server world. */
final class MachineUpgradePortSmoke {
	private MachineUpgradePortSmoke() {}

	static void run(ServerLevel level) {
		verifyFluidRoutes(level);
		var player = new FakePlayer(level, new GameProfile(new UUID(0, 121), "[PBG_Smoke]"));
		var pos = new BlockPos(3, 110, 3);
		player.moveTo(3.5, 110, 5.5);
		verifySavedSlots(level, pos, ModBlocks.MEK_CENTRIFUGE.get());
		verifySavedSlots(level, pos, ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get());
		FactoryFluidPortSmoke.verify(ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get());
		if (MekCompatHooks.isMekanismExtrasLoaded()) {
			verifySavedSlots(level, pos, machine("cosmic_extra_mek_centrifuge_factory"));
			FactoryFluidPortSmoke.verify(machine("cosmic_extra_mek_centrifuge_factory"));
		}
		if (MekCompatHooks.isEvolvedMekanismExtrasLoaded()) {
			verifySavedSlots(level, pos, machine("cosmic_dense_emextra_mek_centrifuge_factory"));
			FactoryFluidPortSmoke.verify(machine("cosmic_dense_emextra_mek_centrifuge_factory"));
		}
		verifyInstaller(level, player, pos, ModBlocks.MEK_APIARY.get(),
				ModBlocks.BASIC_MEK_APIARY_FACTORY.get(), MekanismItems.BASIC_TIER_INSTALLER.get());
		verifyInstaller(level, player, pos, ModBlocks.MEK_CENTRIFUGE.get(),
				ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get(), MekanismItems.BASIC_TIER_INSTALLER.get());
		verifyInstaller(level, player, pos, ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get(),
				ModBlocks.ADVANCED_MEK_CENTRIFUGE_FACTORY.get(), MekanismItems.ADVANCED_TIER_INSTALLER.get());
		verifyInstaller(level, player, pos, ModBlocks.ELITE_MEK_CENTRIFUGE_FACTORY.get(),
				ModBlocks.ULTIMATE_MEK_CENTRIFUGE_FACTORY.get(), MekanismItems.ULTIMATE_TIER_INSTALLER.get());
		for (var family : List.of("mek_apiary_factory", "mek_centrifuge_factory")) {
			verifyRejected(level, player, pos, machine("basic_" + family), MekanismItems.ULTIMATE_TIER_INSTALLER.get(), false);
			verifyCrafting(level, player, pos, "", "basic", family, "");
			verifyCrafting(level, player, pos, "basic", "advanced", family, "");
			verifyCrafting(level, player, pos, "advanced", "elite", family, "");
			verifyCrafting(level, player, pos, "elite", "ultimate", family, "");
			if (MekCompatHooks.isMekanismExtrasLoaded()) {
				verifyInstaller(level, player, pos, machine("supreme_extra_" + family), machine("cosmic_extra_" + family),
						installer("mekanism_extras:cosmic_tier_installer"));
				verifyInstaller(level, player, pos, machine("cosmic_extra_" + family), machine("infinite_extra_" + family),
						installer("mekanism_extras:infinite_tier_installer"));
				verifyCrafting(level, player, pos, "ultimate", "absolute", family, "extra_");
				verifyCrafting(level, player, pos, "absolute_extra", "supreme", family, "extra_");
				verifyCrafting(level, player, pos, "supreme_extra", "cosmic", family, "extra_");
				verifyCrafting(level, player, pos, "cosmic_extra", "infinite", family, "extra_");
			}
			if (MekCompatHooks.isEvolvedMekanismExtrasLoaded()) {
				verifyInstaller(level, player, pos, machine("supreme_quantum_emextra_" + family),
						machine("cosmic_dense_emextra_" + family), installer("emextras:cosmic_dense_tier_installer"));
				verifyInstaller(level, player, pos, machine("cosmic_dense_emextra_" + family),
						machine("infinite_multiversal_emextra_" + family), installer("emextras:infinite_multiversal_tier_installer"));
				verifyCrafting(level, player, pos, "absolute_extra", "absolute_overclocked", family, "emextra_");
				verifyCrafting(level, player, pos, "supreme_extra", "supreme_quantum", family, "emextra_");
				verifyCrafting(level, player, pos, "cosmic_extra", "cosmic_dense", family, "emextra_");
				verifyCrafting(level, player, pos, "infinite_extra", "infinite_multiversal", family, "emextra_");
			}
			if (MekCompatHooks.isEvolvedMekanismLoaded()) {
				verifyCrafting(level, player, pos, "ultimate", "overclocked", family, "");
				verifyCrafting(level, player, pos, "overclocked", "quantum", family, "");
				verifyCrafting(level, player, pos, "quantum", "dense", family, "");
				verifyCrafting(level, player, pos, "dense", "multiversal", family, "");
				verifyCrafting(level, player, pos, "multiversal", "creative", family, "");
				var max = installer("evolvedmekanism:max_tier_installer");
				var limit = machine("multiversal_" + family);
				verifyInstaller(level, player, pos, machine("quantum_" + family), limit, max);
				player.setShiftKeyDown(true);
				try {
					verifyInstaller(level, player, pos, machine("dense_" + family), limit, max);
				} finally {
					player.setShiftKeyDown(false);
				}
				verifyRejected(level, player, pos, limit, max, true);
			}
		}
	}

	private static void verifySavedSlots(ServerLevel level, BlockPos pos, Block block) {
		level.setBlockAndUpdate(pos, block.defaultBlockState());
		try {
			var machine = (TileEntityMekanism) level.getBlockEntity(pos);
			var host = (IMekCentrifugeTile) machine;
			var context = (PbRecipeContext) machine;
			var processor = machine instanceof TileEntityMekCentrifuge single ? single.productivebeesgenesis$getPbProcessor()
					: ((IFactoryPbDelegateAccess) machine).productivebeesgenesis$getPbProcessor();
			var saved = machine.saveWithoutMetadata();
			var upgrade = new ItemStack(ModItems.UPGRADE_PRODUCTIVITY.get(), 4);
			upgrade.getOrCreateTag().putString("variant", "stored");
			var upgradeSlot = new CompoundTag();
			upgradeSlot.put(NBTConstants.ITEM, upgrade.save(new CompoundTag()));
			saved.put(MekCentrifugePbUpgradeHandler.NBT_KEY_INPUT, upgradeSlot.copy());
			saved.put(MekCentrifugePbUpgradeHandler.NBT_KEY_OUTPUT, upgradeSlot.copy());
			machine.load(saved);
			var roundTrip = machine.saveWithoutMetadata();
			check(host.productivebeesgenesis$canUpgradeProduction()
					&& upgradeSlot.equals(roundTrip.get(MekCentrifugePbUpgradeHandler.NBT_KEY_INPUT))
					&& upgradeSlot.equals(roundTrip.get(MekCentrifugePbUpgradeHandler.NBT_KEY_OUTPUT)),
					"Native PB upgrade slots did not survive reload on " + block);

			// Emulate old placement order: PB progress arrives first, the item's inventory arrives afterwards.
			var progress = new CompoundTag();
			progress.putIntArray("productivebeesgenesis_pb_progress", new int[]{17});
			progress.putIntArray("productivebeesgenesis_pb_processing_time", new int[]{89});
			progress.putLongArray("productivebeesgenesis_myriad_pending_fluid", new long[]{53});
			processor.loadAdditional(progress, level.registryAccess());
			var oldInput = cargo(164, 4);
			((BasicInventorySlotAccessor) context.inputSlot(0)).productivebeesgenesis$setStackUnchecked(oldInput.copy());
			var source = new ItemStack(block);
			var snapshot = progress.copy();
			snapshot.put(NBTConstants.ITEMS, DataHandlerUtils.writeContainers(machine.getInventorySlots(null)));
			source.addTagElement("BlockEntityTag", snapshot);
			var mismatch = source.copy();
			mismatch.getTagElement("BlockEntityTag").getList(NBTConstants.ITEMS, Tag.TAG_COMPOUND)
					.getCompound(0).putInt(NBTConstants.SIZE_OVERRIDE, 166);
			block.setPlacedBy(level, pos, machine.getBlockState(), null, mismatch);
			check(!processor.hasRetainedInput(oldInput), "Mismatched stack took legacy work on " + block);
			block.setPlacedBy(level, pos, machine.getBlockState(), null, source);
			check(processor.hasRetainedInput(oldInput) && !processor.hasRetainedInput(cargo(164, 5)),
					"Legacy work did not bind to its exact Forge slot on " + block);
			var migrated = machine.saveWithoutMetadata();
			var expected = migrated.copy();
			context.inputSlot(0).setEmpty();
			processor.tryProcessPbRecipe(0);
			var advanced = machine.saveWithoutMetadata();
			check(advanced.getIntArray("productivebeesgenesis_pb_progress")[0] == 0
					&& advanced.getIntArray("productivebeesgenesis_pb_processing_time")[0] == 0
					&& advanced.getLongArray("productivebeesgenesis_myriad_pending_fluid")[0] == 0
					&& machine.getFluidTanks(null).get(0).getFluidAmount() == 53,
					"Source did not park work and flush its pending honey on " + block);
			check(migrated.equals(expected), "Running source changed its world save on " + block);
			var fresh = (TileEntityMekanism) ((EntityBlock) block).newBlockEntity(pos, block.defaultBlockState());
			fresh.load(migrated.copy());
			var restored = fresh.saveWithoutMetadata();
			check(restored.getIntArray("productivebeesgenesis_pb_progress")[0] == 17
					&& restored.getIntArray("productivebeesgenesis_pb_processing_time")[0] == 89
					&& restored.getLongArray("productivebeesgenesis_myriad_pending_fluid")[0] == 53,
					"New block entity lost saved progress or pending honey on " + block);
			processor.loadAdditional(migrated, level.registryAccess());
			check(processor.hasRetainedInput(oldInput) && migrated.equals(expected),
					"Lost legacy work on same-machine reload of " + block);
		} finally {
			level.removeBlock(pos, false);
		}
	}

	private static void verifyCrafting(ServerLevel level, FakePlayer player, BlockPos pos,
			String fromTier, String toTier, String family, String branch) {
		var from = machine(fromTier.isEmpty() ? family.replace("_factory", "") : fromTier + "_" + family);
		var to = machine(toTier + "_" + branch + family);
		var key = new ResourceLocation("productivebeesgenesis", "factory/" + toTier + "/" + branch + family.replace("_factory", ""));
		var recipe = (ApiaryShapedRecipe) level.getRecipeManager().byKey(key)
				.orElseThrow(() -> new AssertionError("Missing factory recipe " + key));
		var pick = new ItemStack(Items.DIAMOND_PICKAXE);
		var contents = cargo(42, 2);
		level.setBlockAndUpdate(pos, from.defaultBlockState());
		try {
			var source = (TileEntityMekanism) level.getBlockEntity(pos);
			check(pick.isCorrectToolForDrops(source.getBlockState()), "Missing pickaxe tag for " + from);
			craftOutput(source).setStack(contents.copy());
			var tanks = source.getFluidTanks(null);
			tanks.get(tanks.size() - 1).setStack(honey());
			var drops = Block.getDrops(source.getBlockState(), level, pos, source, player, pick);
			check(drops.size() == 1 && drops.get(0).getCount() == 1 && drops.get(0).is(from.asItem()),
					"Pickaxe must drop exactly one machine for " + from);
			var packed = ItemStack.of(drops.get(0).save(new CompoundTag()));
			level.removeBlock(pos, false);
			var grid = NonNullList.withSize(9, ItemStack.EMPTY);
			check(recipe.getIngredients().size() == grid.size(), "Unexpected factory recipe shape for " + key);
			for (int i = 0; i < grid.size(); i++) {
				var ingredient = recipe.getIngredients().get(i);
				if (ingredient.isEmpty()) continue;
				check(ingredient.getItems().length > 0, "Unresolved ingredient at " + key + " slot " + i);
				grid.set(i, ingredient.test(packed) ? packed.copy() : ingredient.getItems()[0].copy());
			}
			check(grid.stream().filter(stack -> stack.is(from.asItem())).count() == 1, "Missing source machine in " + key);
			var expected = recipe.assemble(new TransientCraftingContainer(null, 3, 3, grid), level.registryAccess());
			if (!expected.is(to.asItem()) || expected.getCount() != 1) {
				throw new AssertionError("Empty or wrong recipe result for " + key + ", result=" + expected
						+ ", slots=" + packed.getTagElement("BlockEntityTag").get(NBTConstants.ITEMS));
			}
			if (fromTier.isEmpty()) verifySlotFormats(level, recipe, grid, from, expected);
			var table = new CraftingMenu(1, player.getInventory(), ContainerLevelAccess.create(level, pos));
			for (int i = 0; i < grid.size(); i++) table.getSlot(i + 1).set(grid.get(i).copy());
			check(ItemStack.matches(expected, table.getSlot(0).getItem()), "Wrong workbench result for " + key);
			for (int i = 0; i < grid.size(); i++) {
				check(ItemStack.matches(grid.get(i), table.getSlot(i + 1).getItem()), "Workbench mutated input " + i + " of " + key);
			}
			if (ModList.get().isLoaded("ae2")) {
				WirelessCraftingPortSmoke.verify(player, grid, expected, recipe);
			}
			table.clicked(0, 0, ClickType.PICKUP, player);
			check(ItemStack.matches(expected, table.getCarried()) && table.getSlot(0).getItem().isEmpty(),
					"Taking the workbench output changed the result for " + key);
			for (int i = 0; i < grid.size(); i++) {
				check(table.getSlot(i + 1).getItem().isEmpty(), "Workbench left material " + i + " of " + key);
			}
			var taken = ItemStack.of(table.getCarried().save(new CompoundTag()));
			level.setBlockAndUpdate(pos, to.defaultBlockState());
			check(BlockItem.updateCustomBlockEntityTag(level, player, pos, taken), "Missing machine data on " + key);
			var target = (TileEntityMekanism) level.getBlockEntity(pos);
			check(ItemStack.matches(contents, craftOutput(target).getStack())
					&& target.getInventorySlots(null).stream().filter(slot -> !slot.isEmpty()).count() == 1,
					"Crafting shifted or duplicated cargo on " + key);
			var filled = target.getFluidTanks(null).stream().filter(tank -> !tank.isEmpty()).toList();
			check(filled.size() == 1 && honey().isFluidStackIdentical(filled.get(0).getFluid()),
					"Crafting lost fluid amount or variant on " + key);
		} finally {
			level.removeBlock(pos, false);
		}
	}

	private static mekanism.api.inventory.IInventorySlot craftOutput(TileEntityMekanism machine) {
		return machine instanceof TileEntityMekApiary apiary ? apiary.getOutputSlots().get(0)
				: ((PbRecipeContext) machine).tertiaryOutputSlot(0);
	}

	private static Block machine(String id) {
		var key = new ResourceLocation("productivebeesgenesis", id);
		check(ForgeRegistries.BLOCKS.containsKey(key), "Missing factory " + id);
		return ForgeRegistries.BLOCKS.getValue(key);
	}

	private static Item installer(String id) {
		var key = new ResourceLocation(id);
		check(ForgeRegistries.ITEMS.containsKey(key), "Missing installer " + id);
		return ForgeRegistries.ITEMS.getValue(key);
	}

	private static InteractionResult useInstaller(ServerLevel level, FakePlayer player, BlockPos pos, ItemStack held) {
		player.setItemInHand(InteractionHand.MAIN_HAND, held);
		var hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
		return player.gameMode.useItemOn(player, level, held, InteractionHand.MAIN_HAND, hit);
	}

	private static void verifyRejected(ServerLevel level, FakePlayer player, BlockPos pos, Block from,
			Item installer, boolean atLimit) {
		level.setBlockAndUpdate(pos, from.defaultBlockState());
		try {
			var source = (TileEntityMekanism) level.getBlockEntity(pos);
			var output = source instanceof TileEntityMekApiary apiary ? apiary.getOutputSlots().get(0)
					: ((PbRecipeContext) source).primaryOutputSlot(0);
			var fluid = source instanceof TileEntityMekApiary apiary ? apiary.getFluidTank()
					: ((PbRecipeContext) source).fluidOutputTankForInsert(honey());
			output.setStack(cargo(0, 0));
			fluid.setStack(honey());
			var held = new ItemStack(installer);
			for (boolean sneaking : List.of(false, true)) {
				player.setShiftKeyDown(sneaking);
				var result = useInstaller(level, player, pos, held);
				check((atLimit ? result == InteractionResult.FAIL : !result.consumesAction())
						&& held.getCount() == 1 && player.containerMenu == player.inventoryMenu
						&& level.getBlockEntity(pos) == source && ItemStack.matches(output.getStack(), cargo(0, 0))
						&& honey().isFluidStackIdentical(fluid.getFluid()), "Rejected installer changed " + from + " using " + installer);
			}
		} finally {
			player.setShiftKeyDown(false);
			level.removeBlock(pos, false);
		}
	}

	private static void verifyInstaller(ServerLevel level, FakePlayer player, BlockPos pos,
			Block from, Block to, Item installer) {
		level.setBlockAndUpdate(pos, from.defaultBlockState());
		try {
			var source = (TileEntityMekanism) level.getBlockEntity(pos);
			source.setControlType(RedstoneControl.HIGH);
			int lanes = 0;
			if (source instanceof TileEntityMekApiary apiary) {
				apiary.getOutputSlots().get(0).setStack(cargo(0, 0));
				apiary.getFluidTank().setStack(honey());
			} else {
				var centrifuge = (PbRecipeContext) source;
				lanes = centrifuge.processes();
				if (from == ModBlocks.MEK_CENTRIFUGE.get()) {
					// Simulate stored items for which a recipe or charge capability has disappeared.
					((BasicInventorySlotAccessor) centrifuge.inputSlot(0)).productivebeesgenesis$setStackUnchecked(new ItemStack(Items.STICK, 13));
					((BasicInventorySlotAccessor) energySlot(source)).productivebeesgenesis$setStackUnchecked(new ItemStack(Items.PAPER));
				}
				for (int lane = 0; lane < lanes; lane++) {
					centrifuge.primaryOutputSlot(lane).setStack(cargo(lane, 0));
					centrifuge.secondaryOutputSlot(lane).setStack(cargo(lane, 1));
					centrifuge.tertiaryOutputSlot(lane).setStack(cargo(lane, 2));
				}
				centrifuge.fluidOutputTankForInsert(honey()).setStack(honey());
			}

			var held = new ItemStack(installer, 2);
			var result = useInstaller(level, player, pos, held);
			check(result.consumesAction() && level.getBlockState(pos).is(to), "Right click failed to upgrade " + from);
			check(held.getCount() == 1 && player.containerMenu == player.inventoryMenu,
					"Installer must consume exactly one and leave the menu closed for " + from);
			var target = (TileEntityMekanism) level.getBlockEntity(pos);
			check(target.getControlType() == RedstoneControl.HIGH, "Lost redstone mode on " + to);
			if (target instanceof TileEntityMekApiary apiary) {
				check(ItemStack.matches(cargo(0, 0), apiary.getOutputSlots().get(0).getStack())
						&& honey().isFluidStackIdentical(apiary.getFluidTank().getFluid()), "Lost apiary cargo on " + to);
			} else {
				var centrifuge = (PbRecipeContext) target;
				if (from == ModBlocks.MEK_CENTRIFUGE.get()) {
					var input = new ItemStack(Items.STICK, 13);
					var paper = new ItemStack(Items.PAPER);
					check(ItemStack.matches(input, centrifuge.inputSlot(0).getStack()) && !centrifuge.inputSlot(0).isItemValid(input)
							&& ItemStack.matches(paper, energySlot(target).getStack()) && !energySlot(target).isItemValid(paper),
							"Lost legacy input/energy item or allowed new invalid insertions on " + to);
				}
				for (int lane = 0; lane < centrifuge.processes(); lane++) {
					check(ItemStack.matches(lane < lanes ? cargo(lane, 0) : ItemStack.EMPTY, centrifuge.primaryOutputSlot(lane).getStack())
							&& ItemStack.matches(lane < lanes ? cargo(lane, 1) : ItemStack.EMPTY, centrifuge.secondaryOutputSlot(lane).getStack())
							&& ItemStack.matches(lane < lanes ? cargo(lane, 2) : ItemStack.EMPTY, centrifuge.tertiaryOutputSlot(lane).getStack()),
							"Lost, shifted or duplicated cargo on " + to + " lane " + lane);
				}
				check(honey().isFluidStackIdentical(centrifuge.fluidOutputTank().getFluid()), "Lost fluid on " + to);
			}
		} finally {
			level.removeBlock(pos, false);
		}
	}

	private static void verifySlotFormats(ServerLevel level, ApiaryShapedRecipe recipe, NonNullList<ItemStack> grid,
			Block from, ItemStack expected) {
		var input = grid.stream().filter(item -> item.is(from.asItem())).findFirst().orElseThrow();
		for (var format : List.of("byte", "int", "overflow", "negative", "missing", "float", "duplicate")) {
			var candidate = input.copy();
			var records = candidate.getTagElement("BlockEntityTag").getList(NBTConstants.ITEMS, Tag.TAG_COMPOUND);
			check(records.size() == 1, "Expected one saved slot on " + from);
			var record = records.getCompound(0);
			int index = record.getInt(NBTConstants.SLOT);
			switch (format) {
				case "byte" -> record.putByte(NBTConstants.SLOT, (byte) index);
				case "int" -> record.putInt(NBTConstants.SLOT, index);
				case "overflow" -> record.putInt(NBTConstants.SLOT, index + 256);
				case "negative" -> record.putByte(NBTConstants.SLOT, (byte) -1);
				case "missing" -> record.remove(NBTConstants.SLOT);
				case "float" -> record.putFloat(NBTConstants.SLOT, index + 0.5F);
				case "duplicate" -> records.add(record.copy());
			}
			var before = candidate.copy();
			var variant = NonNullList.withSize(grid.size(), ItemStack.EMPTY);
			for (int i = 0; i < grid.size(); i++) variant.set(i, grid.get(i) == input ? candidate : grid.get(i).copy());
			var result = recipe.assemble(new TransientCraftingContainer(null, 3, 3, variant), level.registryAccess());
			boolean valid = format.equals("byte") || format.equals("int");
			check((valid ? ItemStack.matches(expected, result) : result.isEmpty()) && ItemStack.matches(before, candidate),
					"Unexpected " + format + " slot handling on " + from);
		}
	}

	private static EnergyInventorySlot energySlot(TileEntityMekanism machine) {
		return machine.getInventorySlots(null).stream().filter(EnergyInventorySlot.class::isInstance)
				.map(EnergyInventorySlot.class::cast).findFirst().orElseThrow();
	}

	private static FluidStack honey() {
		var fluid = new FluidStack(ModFluids.HONEY.get(), 777);
		fluid.getOrCreateTag().putString("variant", "upgrade");
		return fluid;
	}

	private static ItemStack cargo(int lane, int index) {
		var stack = new ItemStack(Items.GOLD_INGOT, lane + 1);
		stack.getOrCreateTag().putInt("output", index);
		return stack;
	}

	private static FluidStack taggedWater(String variant, int amount) {
		var fluid = new FluidStack(Fluids.WATER, amount);
		fluid.getOrCreateTag().putString("variant", variant);
		return fluid;
	}

	private static void verifyFluidRoutes(ServerLevel level) {
		var tick = new AtomicLong(7);
		var holder = new MultiFluidTankHolder(2, 100, null, 1, tick::get);
		var host = new MultiFluidTankHostDelegate(() -> level);
		host.setFluidOutputHolder(holder);
		host.setFluidOutputTank(holder.getPrimaryTank());
		host.beginServerProcessingPass();
		host.reserveFluidOutputType(new FluidStack(Fluids.WATER, 25));
		host.reserveFluidOutputType(new FluidStack(Fluids.LAVA, 25));
		var first = taggedWater("Aa", 81);
		var second = taggedWater("BB", 47);
		check(first.getTag().hashCode() == second.getTag().hashCode() && !first.isFluidEqual(second),
				"Expected distinct Forge fluid tags with colliding hashes");
		host.beginServerProcessingPass();
		check(host.fluidOutputTankForInsert(first) == null, "A new fluid took another lane's reservation");
		tick.addAndGet(137);
		host.beginServerProcessingPass();
		var a = host.fluidOutputTankForInsert(first);
		var b = host.fluidOutputTankForInsert(second);
		check(a != null && b != null && a != b, "Abandoned reservations or NBT hash collision blocked a route");
		check(a.insert(first, Action.EXECUTE, AutomationType.INTERNAL).isEmpty()
				&& b.insert(second, Action.EXECUTE, AutomationType.INTERNAL).isEmpty(), "Fluid insertion failed");
		var saved = new CompoundTag();
		holder.writeToNBT(saved, level.registryAccess());
		var restored = new MultiFluidTankHolder(2, 100, null, 1, tick::get);
		restored.readFromNBT(saved, level.registryAccess());
		a = restored.getTankForInsert(first);
		b = restored.getTankForInsert(second);
		check(a != null && b != null && first.isFluidStackIdentical(a.getFluid()) && second.isFluidStackIdentical(b.getFluid()),
				"Fluid identity changed during save/load");
		var side = restored.getTanks(Direction.UP);
		check(side.contains(a) && side.contains(b), "Sided extraction missed a filled tank");
		check(a.drain(35, FluidAction.EXECUTE).getAmount() == 35
				&& b.drain(second, FluidAction.SIMULATE).isFluidStackIdentical(second), "Sided extraction failed");
		var next = new FluidStack(Fluids.LAVA, 15);
		restored.beginServerProcessingPass();
		check(restored.getTankForInsert(next) == null && a.getFluidAmount() == 46 && b.getFluidAmount() == 47,
				"Partial or simulated extraction freed a route");
		check(b.drain(second, FluidAction.EXECUTE).isFluidStackIdentical(second), "Full drain lost a variant");
		tick.addAndGet(103);
		restored.beginServerProcessingPass();
		check(restored.getTankForInsert(next) == b && restored.getTankForInsert(first) == a
				&& a.getFluidAmount() == 46 && host.getFluidOutputTankCount() == 2, "Failed to reuse only the emptied route");
	}

	static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
