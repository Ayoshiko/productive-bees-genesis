package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.init.ModItems;
import com.google.gson.JsonArray;
import com.mojang.authlib.GameProfile;
import cy.jdkdigital.productivebees.common.block.AdvancedBeehive;
import cy.jdkdigital.productivebees.init.ModBlocks;
import cy.jdkdigital.productivebees.state.properties.VerticalHive;
import cy.jdkdigital.productivelib.common.block.entity.InventoryHandlerHelper;
import cy.jdkdigital.productivelib.common.block.entity.UpgradeableBlockEntity;
import cy.jdkdigital.productivelib.container.ManualSlotItemHandler;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayer;

/** PB 12 uses different entry points for slot placement, capability insertion and shift-use. */
final class MachinePbUpgradeParitySmoke {
	private static final BlockPos POS = new BlockPos(4, 112, 4);

	private MachinePbUpgradeParitySmoke() {}

	static void verify(ServerLevel level, JsonArray checks) {
		var hive = ModBlocks.HIVES.values().stream().map(holder -> holder.get())
				.filter(AdvancedBeehive.class::isInstance).findFirst().orElseThrow();
		var expanded = hive.defaultBlockState().setValue(AdvancedBeehive.EXPANDED, VerticalHive.UP);
		verifySlots(level, expanded, true);
		for (var block : List.of(ModBlocks.CENTRIFUGE, ModBlocks.POWERED_CENTRIFUGE, ModBlocks.HEATED_CENTRIFUGE)) {
			verifySlots(level, block.get().defaultBlockState(), false);
		}
		checks.add("PB12 hive and three centrifuges enforce functional upgrade type, uniqueness and stack limits in menus and handlers");
		var player = new FakePlayer(level, new GameProfile(new UUID(0, 124), "[PBG_PB12]"));
		player.moveTo(Vec3.atCenterOf(POS.above()));
		player.setShiftKeyDown(true);
		try {
			level.setBlock(POS, expanded, 2);
			var machine = (UpgradeableBlockEntity) level.getBlockEntity(POS);
			check(machine != null && machine.acceptsUpgrades(), "PB hive was not expanded");
			var wrong = upgrade(ModItems.RAW_ORE_SMELTING_UPGRADE.get());
			check(!use(player, wrong) && wrong.getCount() == 5 && machine.getUpgradeCount(wrong.getItem()) == 0,
					"Shift-use consumed an unsupported smelting upgrade");
			var held = upgrade(ModItems.ESSENCE_CONVERSION_UPGRADE.get());
			var slots = machine.getUpgradeHandler().resolve().orElseThrow();
			check(use(player, held) && held.getCount() == 4 && ItemStack.matches(held.copyWithCount(1), slots.getStackInSlot(0)),
					"Shift-use lost the upgrade tag or consumed an incorrect quantity");
			check(!use(player, held) && held.getCount() == 4 && machine.getUpgradeCount(held.getItem()) == 1,
					"Shift-use consumed a duplicate functional upgrade");
			for (int index = 1; index < slots.getSlots(); index++) {
				slots.setStackInSlot(index, new ItemStack(cy.jdkdigital.productivebees.init.ModItems.UPGRADE_TIME.get()));
			}
			var full = upgrade(ModItems.BYPRODUCT_DESTRUCTION_UPGRADE.get());
			check(!use(player, full) && full.getCount() == 5 && machine.getUpgradeCount(full.getItem()) == 0,
					"Full PB upgrade inventory consumed an upgrade");
		} finally {
			level.removeBlock(POS, false);
		}
		checks.add("PB12 shift-use consumes exactly one tagged upgrade and returns wrong-machine, duplicate and full-inventory attempts");
	}

	private static void verifySlots(ServerLevel level, BlockState state, boolean hive) {
		var tile = ((EntityBlock) state.getBlock()).newBlockEntity(POS, state);
		check(tile instanceof UpgradeableBlockEntity, "Missing native upgrade host " + state);
		tile.setLevel(level);
		var machine = (UpgradeableBlockEntity) tile;
		var slots = (InventoryHandlerHelper.UpgradeHandler) machine.getUpgradeHandler().resolve().orElseThrow();
		var menu = new ManualSlotItemHandler(slots, 0, 0, 0);
		var second = new ManualSlotItemHandler(slots, 1, 0, 0);
		check(!menu.mayPlace(new ItemStack(Items.DIAMOND))
				&& menu.mayPlace(new ItemStack(cy.jdkdigital.productivebees.init.ModItems.UPGRADE_TIME.get())),
				"PB native upgrade predicate changed on " + state);
		for (Item item : List.of(ModItems.BYPRODUCT_DESTRUCTION_UPGRADE.get(), ModItems.ESSENCE_CONVERSION_UPGRADE.get(),
				ModItems.RAW_ORE_SMELTING_UPGRADE.get(), ModItems.GENE_TYPE_ONLY_UPGRADE.get(), ModItems.GENE_FULL_PURITY_UPGRADE.get())) {
			var offered = upgrade(item);
			boolean allowed = item == ModItems.BYPRODUCT_DESTRUCTION_UPGRADE.get() || item == ModItems.ESSENCE_CONVERSION_UPGRADE.get()
					|| !hive && item == ModItems.RAW_ORE_SMELTING_UPGRADE.get();
			check(menu.mayPlace(offered) == allowed && slots.isItemValid(0, offered) == allowed,
					"Menu and handler disagree on " + item + " for " + state);
			var remainder = offered.copyWithCount(allowed ? 4 : 5);
			check(ItemStack.matches(slots.insertItem(0, offered, true), remainder) && slots.getStackInSlot(0).isEmpty()
					&& (!allowed || menu.getMaxStackSize(offered) == 1), "Simulation or menu limit failed for " + item);
			check(ItemStack.matches(slots.insertItem(0, offered, false), remainder) && offered.getCount() == 5
					&& machine.getUpgradeCount(item) == (allowed ? 1 : 0), "Incorrect PB upgrade quantity " + item);
			if (!allowed) continue;
			check(ItemStack.matches(slots.getStackInSlot(0), offered.copyWithCount(1)) && !second.mayPlace(offered)
					&& ItemStack.matches(slots.insertItem(1, offered, false), offered) && slots.getStackInSlot(1).isEmpty(),
					"PB accepted a duplicate or altered NBT " + item);
			check(ItemStack.matches(slots.extractItem(0, 1, false, false), offered.copyWithCount(1))
					&& second.mayPlace(offered), "PB removal did not reopen the upgrade slot " + item);
		}
	}

	private static ItemStack upgrade(Item item) {
		var stack = new ItemStack(item, 5);
		stack.getOrCreateTag().putString("variant", "pb12");
		return stack;
	}

	private static boolean use(FakePlayer player, ItemStack held) {
		player.setItemInHand(InteractionHand.MAIN_HAND, held);
		var hit = new BlockHitResult(Vec3.atCenterOf(POS), Direction.UP, POS, false);
		return held.getItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit)).consumesAction();
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
