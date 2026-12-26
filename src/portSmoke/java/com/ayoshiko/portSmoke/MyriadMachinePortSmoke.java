package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.MyriadBeeTypeCache;
import com.ayoshiko.productivebeesgenesis.MyriadCreationsEventHandler;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.mixin.accessor.CentrifugeBlockEntityAccessor;
import cy.jdkdigital.productivebees.common.block.entity.CentrifugeBlockEntity;
import cy.jdkdigital.productivebees.common.recipe.CentrifugeRecipe;
import cy.jdkdigital.productivebees.init.ModFluids;
import cy.jdkdigital.productivebees.init.ModItems;
import cy.jdkdigital.productivelib.common.block.entity.InventoryHandlerHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.fluids.FluidStack;

import java.util.Arrays;
import java.util.List;

import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** Distinguish the machines' dynamic selection from the static byproducts visible to adapters. */
final class MyriadMachinePortSmoke {
	private CentrifugeBlockEntity pb;
	private InventoryHandlerHelper.BlockEntityItemStackHandler inventory;
	private TileEntityMekCentrifuge mek;

	void place(ServerLevel level, BlockPos origin) {
		var id = ResourceLocation.parse("productivebees:centrifuge/myriadcreations");
		var recipe = (CentrifugeRecipe) level.getRecipeManager().byKey(id).orElseThrow();
		var comb = recipe.ingredient.getItems()[0].copy();
		check(MyriadCreationsEventHandler.isMyriadCreationsHoneycomb(comb) && comb.getCount() == 1
				&& recipe.ingredient.test(comb), "Invalid PB Myriad example");
		check(level.setBlockAndUpdate(origin, cy.jdkdigital.productivebees.init.ModBlocks.CENTRIFUGE.get().defaultBlockState())
				&& level.setBlockAndUpdate(origin.east(2), ModBlocks.MEK_CENTRIFUGE.get().defaultBlockState()),
				"Cannot place Myriad centrifuges");
		pb = (CentrifugeBlockEntity) level.getBlockEntity(origin);
		inventory = (InventoryHandlerHelper.BlockEntityItemStackHandler) ((CentrifugeBlockEntityAccessor) pb)
				.productivebeesgenesis$getInventoryHandler().orElseThrow(() -> new AssertionError("PB inventory unavailable"));
		mek = (TileEntityMekCentrifuge) level.getBlockEntity(origin.east(2));
		check(pb.canProcessItemStack(comb) && mek.containsRecipe(comb), "A centrifuge rejected the Myriad comb");
		inventory.setStackInSlot(InventoryHandlerHelper.INPUT_SLOT, comb.copy());
		mek.inputSlot(0).setStack(comb.copy());
		check(PortSmoke.receiveEnergy(mek) > 0, "No energy accepted by the Myriad centrifuge");
	}

	boolean verifyReady() {
		if (!inventory.getStackInSlot(InventoryHandlerHelper.INPUT_SLOT).isEmpty() || !mek.inputSlot(0).isEmpty()) return false;
		var honey = new FluidStack(ModFluids.HONEY.get(), 100);
		var pbFluid = pb.getCapability(ForgeCapabilities.FLUID_HANDLER)
				.orElseThrow(() -> new AssertionError("PB fluid tank unavailable")).getFluidInTank(0);
		check(honey.isFluidStackIdentical(pbFluid) && honey.isFluidStackIdentical(mek.fluidOutputTank().getFluid()),
				"Myriad fluid amount changed: " + state());
		int wax = 0;
		int random = 0;
		for (int slot : inventory.getOutputSlots()) {
			var output = inventory.getStackInSlot(slot);
			if (output.isEmpty()) continue;
			if (output.is(ModItems.WAX.get())) wax += output.getCount();
			else random += randomCombCount(output);
		}
		check(wax == 1 && random == 1, "PB Myriad completion lost or duplicated a byproduct: " + state());
		int produced = 0;
		for (var slot : List.of(mek.primaryOutputSlot(0), mek.secondaryOutputSlot(0), mek.tertiaryOutputSlot(0))) {
			if (!slot.isEmpty()) produced += randomCombCount(slot.getStack());
		}
		check(produced == 1, "Mek Myriad output changed: " + state());
		return true;
	}

	private static int randomCombCount(ItemStack output) {
		check(!MyriadCreationsEventHandler.isMyriadCreationsItem(output)
				&& Arrays.stream(MyriadBeeTypeCache.cachedHoneycombTemplates()).anyMatch(s -> ItemStack.isSameItemSameTags(s, output)),
				"Output not found among the loaded PB comb templates: " + output.save(new net.minecraft.nbt.CompoundTag()));
		return output.getCount();
	}

	String state() {
		return "Myriad PB=" + inventory.serializeNBT() + ", progress=" + pb.recipeProgress + ", Mek input=" + mek.inputSlot(0).getStack()
				+ ", honey=" + mek.fluidOutputTank().getFluidAmount() + ", templates=" + MyriadBeeTypeCache.cachedHoneycombTemplates().length;
	}
}
