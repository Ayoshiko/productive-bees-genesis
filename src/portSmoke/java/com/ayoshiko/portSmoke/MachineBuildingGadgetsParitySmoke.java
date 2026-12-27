package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.apiary.PbUpgradeType;
import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext;
import com.direwolf20.buildinggadgets2.common.blockentities.RenderBlockBE;
import com.direwolf20.buildinggadgets2.common.events.ServerBuildList;
import com.direwolf20.buildinggadgets2.common.events.ServerBuildList.BuildType;
import com.direwolf20.buildinggadgets2.common.events.ServerTickHandler;
import com.direwolf20.buildinggadgets2.common.worlddata.BG2Data;
import com.direwolf20.buildinggadgets2.util.GadgetNBT;
import com.direwolf20.buildinggadgets2.util.datatypes.StatePos;
import com.google.gson.JsonArray;
import com.mojang.authlib.GameProfile;
import cy.jdkdigital.productivebees.init.ModFluids;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import mekanism.api.RelativeSide;
import mekanism.api.Upgrade;
import mekanism.api.inventory.IInventorySlot;
import mekanism.api.math.FloatingLong;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.component.config.DataType;
import mekanism.common.tile.interfaces.IRedstoneControl.RedstoneControl;
import mekanism.common.tile.interfaces.ISideConfiguration;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;

import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** Forge BG2 uses saveWithFullMetadata/load. Exercise both operations through its real queues and render blocks. */
final class MachineBuildingGadgetsParitySmoke {
	private static final BlockPos FROM = new BlockPos(3, 114, 3);
	private static final BlockPos TO = FROM.east(2);

	private MachineBuildingGadgetsParitySmoke() {}

	static void verify(ServerLevel level, JsonArray checks) {
		var player = new FakePlayer(level, new GameProfile(new UUID(0, 126), "[PBG_BG2]"));
		player.moveTo(3.5, 114, 5.5);
		for (var block : List.of(ModBlocks.MEK_APIARY.get(), ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get())) {
			var gadget = new ItemStack(ForgeRegistries.ITEMS.getValue(ResourceLocation.parse("buildinggadgets2:gadget_cut_paste")));
			check(!gadget.isEmpty(), "Missing BG2 cut/paste gadget");
			player.setItemInHand(InteractionHand.MAIN_HAND, gadget);
			var id = GadgetNBT.getUUID(gadget);
			var data = BG2Data.get(level.getServer().overworld());
			try {
				move(level, player, block, data, id, gadget);
			} finally {
				data.getCopyPasteList(id, true);
				data.getTEMap(id);
				data.removeFromUndoList(id);
				level.removeBlock(FROM, false);
				level.removeBlock(TO, false);
			}
		}
		checks.add("Building Gadgets 2 cut/paste and BlockEntityTag reload preserve machine owner, redstone, sides, energy, upgrades, bee, tagged cargo and custody");
	}

	private static void move(ServerLevel level, FakePlayer player, Block block, BG2Data data, UUID id, ItemStack gadget) {
		check(level.setBlockAndUpdate(FROM, block.defaultBlockState()), "Could not place BG2 fixture " + block);
		var source = (TileEntityMekanism) level.getBlockEntity(FROM);
		source.setOwnerUUID(player.getUUID());
		source.setControlType(RedstoneControl.HIGH);
		source.getComponent().addUpgrades(Upgrade.ENERGY, 2);
		source.getEnergyContainers(null).get(0).setEnergy(FloatingLong.create(731));
		var sides = ((ISideConfiguration) source).getConfig().getConfig(TransmissionType.ITEM);
		var side = sides.getDataType(RelativeSide.TOP) == DataType.NONE ? DataType.OUTPUT : DataType.NONE;
		sides.setDataType(side, RelativeSide.TOP);
		var bee = new CompoundTag();
		if (source instanceof TileEntityMekApiary hive) {
			bee.putString("type", "productivebees:iron");
			bee.putString("id", "productivebees:configurable_bee");
			bee.putInt("bee_behavior", 2);
			hive.getBeeSlot(0).setBeeData(bee.copy());
			check(hive.installPbUpgrade(PbUpgradeType.GENE_SAMPLER), "Missing PB upgrade for BG2");
		}
		var stack = new ItemStack(Items.DIAMOND, 7);
		stack.getOrCreateTag().putString("variant", "BG2");
		output(source).setStack(stack.copy());
		var honey = new FluidStack(ModFluids.HONEY.get(), 313);
		honey.getOrCreateTag().putString("variant", "BG2");
		source.getFluidTanks(null).get(0).setStack(honey.copy());
		OutputCustody.of(source).localItem(0).retainItem(stack.copyWithCount(2), "BG2");
		var custody = OutputCustody.of(source).save(level.registryAccess());
		var cut = new ServerBuildList(level, new ArrayList<>(List.of(new StatePos(Blocks.AIR.defaultBlockState(), FROM))),
				(byte) 0, player.getUUID(), false, false, UUID.randomUUID(), gadget, BuildType.CUT, false, BlockPos.ZERO, null, 0);
		cut.cutStart = FROM;
		cut.addToBuiltList(new StatePos(Blocks.AIR.defaultBlockState(), BlockPos.ZERO));
		ServerTickHandler.cut(cut, player);
		finishAnimation(level, FROM);
		check(level.getBlockState(FROM).isAir() && source.isRemoved(), "BG2 left the source machine behind");
		var blocks = data.getCopyPasteList(id, true);
		var tags = data.getTEMap(id);
		check(blocks != null && blocks.size() == 1 && blocks.get(0).state.is(block) && tags != null && tags.size() == 1,
				"BG2 did not capture the machine state and metadata for " + block);
		var paste = new ServerBuildList(level, blocks, (byte) 0, player.getUUID(), false, false, UUID.randomUUID(),
				gadget, BuildType.BUILD, false, TO, null, 0);
		paste.teData = tags;
		ServerTickHandler.build(paste, player);
		check(tags.isEmpty(), "BG2 did not consume the captured block entity");
		finishAnimation(level, TO);
		check(level.getBlockState(TO).is(block), "BG2 did not place " + block);
		var target = (TileEntityMekanism) level.getBlockEntity(TO);
		var item = new ItemStack(block);
		target.saveToItem(item);
		var copy = (TileEntityMekanism) ((EntityBlock) block).newBlockEntity(TO, target.getBlockState());
		copy.load(ItemStack.of(item.save(new CompoundTag())).getTagElement("BlockEntityTag"));
		for (var tile : List.of(target, copy)) {
			String stage = (tile == target ? "BG2 paste " : "BG2 item reload ") + block;
			check(player.getUUID().equals(tile.getOwnerUUID()) && tile.getControlType() == RedstoneControl.HIGH
					&& ((ISideConfiguration) tile).getConfig().getConfig(TransmissionType.ITEM).getDataType(RelativeSide.TOP) == side,
					stage + " lost security, control mode or sides");
			check(tile.getComponent().getUpgrades(Upgrade.ENERGY) == 2
					&& tile.getEnergyContainers(null).get(0).getEnergy().equals(FloatingLong.create(731)), stage + " lost energy or upgrades");
			if (tile instanceof TileEntityMekApiary hive) {
				check(bee.equals(hive.getBeeSlot(0).getBeeData()) && hive.getPbUpgradeInstalledCount(PbUpgradeType.GENE_SAMPLER) == 1,
						stage + " lost bee or sampler");
			}
			check(ItemStack.matches(stack, output(tile).getStack()) && honey.isFluidStackIdentical(tile.getFluidTanks(null).get(0).getFluid())
					&& custody.equals(OutputCustody.of(tile).save(level.registryAccess())), stage + " changed cargo or custody");
			((ISideConfiguration) tile).getEjector().tickServer();
			check(ItemStack.matches(stack.copyWithCount(9), output(tile).getStack()) && OutputCustody.of(tile).requests().isEmpty(),
					stage + " failed to reconcile the retained output");
		}
	}

	private static IInventorySlot output(TileEntityMekanism tile) {
		return tile instanceof TileEntityMekApiary hive ? hive.getOutputSlots().get(0) : ((PbRecipeContext) tile).primaryOutputSlot(0);
	}

	private static void finishAnimation(ServerLevel level, BlockPos pos) {
		check(level.getBlockEntity(pos) instanceof RenderBlockBE, "Expected actual BG2 render block at " + pos);
		for (int tick = 0; tick < 100 && level.getBlockEntity(pos) instanceof RenderBlockBE render; tick++) render.tickServer();
		check(!(level.getBlockEntity(pos) instanceof RenderBlockBE), "BG2 render block stalled at " + pos);
	}
}
