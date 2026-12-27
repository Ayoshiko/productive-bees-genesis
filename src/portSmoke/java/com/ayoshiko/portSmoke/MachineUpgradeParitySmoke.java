package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.MekCompatHooks;
import com.google.gson.JsonArray;
import com.mojang.authlib.GameProfile;
import java.util.UUID;
import mekanism.common.registries.MekanismItems;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.interfaces.ISideConfiguration;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

/** Uses an ItemTierInstaller in the smoke world, including paths not exercised by crafting. */
final class MachineUpgradeParitySmoke {
	private static final BlockPos POS = new BlockPos(3, 112, 3);

	private MachineUpgradeParitySmoke() {}

	static void verify(ServerLevel level, JsonArray checks) {
		var player = new FakePlayer(level, new GameProfile(new UUID(0, 125), "[PBG_Tier]"));
		player.moveTo(3.5, 112, 5.5);
		var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
		boolean previous = mode.get();
		try {
			mode.set(true);
			MachineCustodyParitySmoke.verify(level, checks);
			MachineLegacyInventoryParitySmoke.verify(level, checks);
			if (ModList.get().isLoaded("buildinggadgets2")) MachineBuildingGadgetsParitySmoke.verify(level, checks);
			verifySparseFactory(level, player);
			checks.add("Tier installer preserves sparse tagged tanks and settles a 73/100 mB receipt once across reload (217 mB total)");
			if (MekCompatHooks.isEvolvedMekanismExtrasLoaded()) {
				verifyShrinkingHive(level, player);
				checks.add("Shrinking EME apiary tier installer rejects full and unsettled outputs, preserves tagged tail cargo after reload");
			}
		} finally {
			mode.set(previous);
			level.removeBlock(POS, false);
		}
	}

	private static void verifySparseFactory(ServerLevel level, FakePlayer player) {
		level.setBlockAndUpdate(POS, ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get().defaultBlockState());
		var source = (TileEntityMekanism) level.getBlockEntity(POS);
		var tanks = source.getFluidTanks(null);
		int last = tanks.size() - 1;
		check(last > 1, "Missing multi-tank installer source");
		var water = new FluidStack(Fluids.WATER, 117);
		water.getOrCreateTag().putString("variant", "installer");
		tanks.get(0).setStack(water.copy());
		var custody = OutputCustody.of(source);
		check(custody.localFluid(last).handoffLocalFluid(water, 100, FluidStack.EMPTY, "factory-tank:" + last,
				() -> { throw new IllegalStateException("receipt unavailable"); }, () -> {
					tanks.get(last).setStack(new FluidStack(water, 73));
					throw new IllegalStateException("partial local delivery");
				}) == 100, "Factory did not preserve partial local delivery");
		var captured = custody.save(level.registryAccess());
		var saved = captured.getList("local", Tag.TAG_COMPOUND).getCompound(0).getCompound("request");
		saved.getCompound("fluid").getCompound("Tag").putString("variant", "changed");
		check(!captured.equals(custody.save(level.registryAccess())), "Serialized receipt shares its tag with live custody");
		var held = new ItemStack(MekanismItems.ADVANCED_TIER_INSTALLER.get(), 2);
		ModConfig.SERVER.mekCentrifugeMultiFluidTank.set(false);
		use(level, player, held);
		check(level.getBlockEntity(POS) == source && held.getCount() == 2 && custody.localFluidBlocked(last)
				&& tanks.get(last).getFluidAmount() == 73, "Installer moved a pending tail receipt into one tank");
		ModConfig.SERVER.mekCentrifugeMultiFluidTank.set(true);
		use(level, player, held);
		var target = (TileEntityMekanism) level.getBlockEntity(POS);
		check(target.getBlockState().is(ModBlocks.ADVANCED_MEK_CENTRIFUGE_FACTORY.get()) && held.getCount() == 1
				&& OutputCustody.of(target).localFluidBlocked(last) && target.getFluidTanks(null).get(last).getFluidAmount() == 73,
				"Installer moved the partial receipt away from its original tank");
		for (int pass = 0; pass < 2; pass++) {
			if (pass == 1) target = reload(target);
			((ISideConfiguration) target).getEjector().tickServer();
			var after = target.getFluidTanks(null);
			check(water.isFluidStackIdentical(after.get(0).getFluid())
					&& new FluidStack(water, 100).isFluidStackIdentical(after.get(last).getFluid())
					&& after.stream().mapToInt(tank -> tank.getFluidAmount()).sum() == 217
					&& OutputCustody.of(target).requests().isEmpty(), "Factory replayed partial receipt on pass " + pass);
		}
		level.removeBlock(POS, false);
	}

	private static void verifyShrinkingHive(ServerLevel level, FakePlayer player) {
		var from = ForgeRegistries.BLOCKS.getValue(ResourceLocation.parse("productivebeesgenesis:supreme_quantum_emextra_mek_apiary_factory"));
		var to = ForgeRegistries.BLOCKS.getValue(ResourceLocation.parse("productivebeesgenesis:cosmic_dense_emextra_mek_apiary_factory"));
		var installer = ForgeRegistries.ITEMS.getValue(ResourceLocation.parse("emextras:cosmic_dense_tier_installer"));
		level.setBlockAndUpdate(POS, from.defaultBlockState());
		var source = (TileEntityMekApiary) level.getBlockEntity(POS);
		var outputs = source.getOutputSlots();
		int last = outputs.size() - 1;
		var preview = (TileEntityMekApiary) ((EntityBlock) to).newBlockEntity(POS, to.defaultBlockState());
		check(last >= preview.getOutputSlots().size(), "Installer test requires shrinking output pages");
		var held = new ItemStack(installer, 2);
		for (int index = 0; index <= last; index++) outputs.get(index).setStack(cargo(index));
		use(level, player, held);
		check(held.getCount() == 2 && level.getBlockEntity(POS) == source, "Installer accepted more variants than fit");
		for (int index = 0; index <= last; index++) {
			check(ItemStack.matches(outputs.get(index).getStack(), cargo(index)), "Rejected installer changed output " + index);
			if (index != last && index != 1) outputs.get(index).setStack(ItemStack.EMPTY);
		}
		var receipt = OutputCustody.of(source).localItem(last);
		receipt.retainItem(cargo(last), "tail");
		use(level, player, held);
		check(held.getCount() == 2 && level.getBlockEntity(POS) == source && receipt.amount() == 3,
				"Installer lost a resolved tail request that had not yet been returned");
		((ISideConfiguration) source).getEjector().tickServer();
		check(receipt.sequence() == null && outputs.get(last).getStack().getCount() == 6, "Failed to clear the tail request");
		use(level, player, held);
		var target = (TileEntityMekApiary) level.getBlockEntity(POS);
		check(target.getBlockState().is(to) && held.getCount() == 1, "Installer rejected a sparse tail that fits");
		for (var machine : java.util.List.of(target, (TileEntityMekApiary) reload(target))) {
			var after = machine.getOutputSlots();
			check(ItemStack.matches(after.get(0).getStack(), cargo(last).copyWithCount(6))
					&& ItemStack.matches(after.get(1).getStack(), cargo(1))
					&& after.stream().mapToInt(slot -> slot.getStack().getCount()).sum() == 9,
					"Shrinking installer lost, changed or duplicated tail cargo");
		}
	}

	private static void use(ServerLevel level, FakePlayer player, ItemStack held) {
		player.setItemInHand(InteractionHand.MAIN_HAND, held);
		var hit = new BlockHitResult(Vec3.atCenterOf(POS), Direction.UP, POS, false);
		player.gameMode.useItemOn(player, level, held, InteractionHand.MAIN_HAND, hit);
	}

	private static ItemStack cargo(int index) {
		var stack = new ItemStack(Items.DIAMOND, 3);
		stack.getOrCreateTag().putInt("identity", index);
		return stack;
	}

	private static TileEntityMekanism reload(TileEntityMekanism machine) {
		var state = machine.getBlockState();
		var item = new ItemStack(state.getBlock());
		machine.saveToItem(item);
		var packed = ItemStack.of(item.save(new CompoundTag())).getTagElement("BlockEntityTag");
		var copy = (TileEntityMekanism) ((EntityBlock) state.getBlock()).newBlockEntity(POS, state);
		copy.load(packed);
		return copy;
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
