package com.ayoshiko.productivebeesgenesis.recipe;

import com.ayoshiko.productivebeesgenesis.apiary.MekApiaryBlock;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeBlock;
import com.ayoshiko.productivebeesgenesis.util.DevLog;
import com.google.gson.JsonObject;
import mekanism.api.NBTConstants;
import mekanism.common.recipe.upgrade.MekanismShapedRecipe;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.block.Block;

import java.util.List;

/** Transfers machine contents and settings into the actual layout of the upgraded block. */
public final class ApiaryShapedRecipe extends MekanismShapedRecipe {

	public static final RecipeSerializer<ApiaryShapedRecipe> SERIALIZER = new ApiaryShapedRecipeSerializer();


	public ApiaryShapedRecipe(ShapedRecipe internal) {
		super(internal);
	}

	@Override
	public RecipeSerializer<?> getSerializer() {
		return SERIALIZER;
	}

	@Override
	public ItemStack assemble(CraftingContainer inv, RegistryAccess registries) {
		ItemStack template = getResultItem(registries);
		if (template.isEmpty()) {
			return ItemStack.EMPTY;
		}
		if (!(template.getItem() instanceof BlockItem blockItem)) {
			return super.assemble(inv, registries);
		}
		Block outputBlock = blockItem.getBlock();
		boolean isApiary = outputBlock instanceof MekApiaryBlock<?, ?>;
		boolean isCentrifuge = outputBlock instanceof MekCentrifugeBlock<?, ?>;
		if (!isApiary && !isCentrifuge) {
			return super.assemble(inv, registries);
		}
		List<ItemStack> machineInputs = ApiaryCraftingDataTransfer.collectMachineInputs(inv, isApiary, isCentrifuge);
		for (ItemStack input : inv.getItems()) {
			if (input.hasTag() && input.getItem() instanceof BlockItem ingredient
					&& (ingredient.getBlock() instanceof MekApiaryBlock<?, ?> || ingredient.getBlock() instanceof MekCentrifugeBlock<?, ?>)
					&& !machineInputs.contains(input)) {
				return ItemStack.EMPTY;
			}
		}
		if (machineInputs.isEmpty()) {
			return super.assemble(inv, registries);
		}

		// Let Mekanism merge its machine settings and energy. The original stacks keep the
		// inventories and fluids so each can be placed once in the actual target layout.
		NonNullList<ItemStack> standardInputs = NonNullList.withSize(inv.getContainerSize(), ItemStack.EMPTY);
		for (int slot = 0; slot < inv.getContainerSize(); slot++) {
			ItemStack original = inv.getItem(slot);
			ItemStack prepared = original;
			if (machineInputs.contains(original)) {
				prepared = original.copy();
				CompoundTag data = prepared.getTagElement("BlockEntityTag");
				if (data != null) {
					data.remove(NBTConstants.ITEMS);
					data.remove(NBTConstants.FLUID_TANKS);
				}
			}
			standardInputs.set(slot, prepared);
		}
		CraftingContainer standard = new TransientCraftingContainer(null, inv.getWidth(), inv.getHeight(), standardInputs);
		ItemStack result = super.assemble(standard, registries);
		if (result.isEmpty()) {
			return ItemStack.EMPTY;
		}
		try {
			boolean transferred = isApiary ? ApiaryCraftingInventoryTransfer.transfer(machineInputs, result)
					: LegacyMachineInventory.transferCentrifuge(machineInputs, result);
			if (!transferred) {
				return ItemStack.EMPTY;
			}
			ApiaryCraftingDataTransfer.transferAllBlockEntityData(machineInputs, result, outputBlock, isApiary);
			LegacyMachineInventory.removeTransferredDropSlots(result);
			MachineCraftingFluidTransfer.transfer(machineInputs, result, registries);
			if (machineInputs.size() == 1 && machineInputs.get(0).hasCustomHoverName()) {
				result.setHoverName(machineInputs.get(0).getHoverName());
			}
		} catch (RuntimeException e) {
			DevLog.error("合成升级: 自定义数据无法完整转移，拒绝合成", e);
			return ItemStack.EMPTY;
		}

		return result;
	}

	private static final class ApiaryShapedRecipeSerializer implements RecipeSerializer<ApiaryShapedRecipe> {
		private final ShapedRecipe.Serializer vanilla = new ShapedRecipe.Serializer();

		@Override
		public ApiaryShapedRecipe fromJson(ResourceLocation id, JsonObject json) {
			return new ApiaryShapedRecipe(vanilla.fromJson(id, json));
		}

		@Override
		public ApiaryShapedRecipe fromNetwork(ResourceLocation id, FriendlyByteBuf buffer) {
			ShapedRecipe recipe = vanilla.fromNetwork(id, buffer);
			return recipe == null ? null : new ApiaryShapedRecipe(recipe);
		}

		@Override
		public void toNetwork(FriendlyByteBuf buffer, ApiaryShapedRecipe recipe) {
			vanilla.toNetwork(buffer, recipe.getInternal());
		}
	}
}
