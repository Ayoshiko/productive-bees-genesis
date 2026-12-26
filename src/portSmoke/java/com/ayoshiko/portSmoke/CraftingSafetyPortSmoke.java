package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.port.ForgeRecipeCodecs;
import com.ayoshiko.productivebeesgenesis.recipe.ApiaryShapedRecipe;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import cy.jdkdigital.productivebees.common.item.BeeCage;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraftforge.fml.ModList;

import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** Exercise the recipes loaded by Forge, including the ingredients sent to a multiplayer client. */
final class CraftingSafetyPortSmoke {
	private CraftingSafetyPortSmoke() {}

	static void verify(ServerLevel level, JsonArray checks) {
		boolean patchouli = ModList.get().isLoaded("patchouli");
		guide(level, "guide_book", "bee_cage", patchouli);
		guide(level, "guide_book_sturdy", "sturdy_bee_cage", patchouli);
		checks.add(patchouli ? "normal and sturdy guide recipes reject captured bees before and after network serialization"
				: "guide recipes are absent without Patchouli");
		merge(level, true);
		merge(level, false);
		checks.add("idle machine pairs can merge, while retained output, smelting work and pending honey stay with the inputs");
	}

	private static void guide(ServerLevel level, String name, String item, boolean patchouli) {
		var id = ResourceLocation.parse("productivebeesgenesis:" + name);
		var loaded = level.getRecipeManager().byKey(id);
		if (!patchouli) {
			check(loaded.isEmpty(), "Loaded guide without Patchouli: " + id);
			return;
		}
		var recipe = (ShapelessRecipe) loaded.orElseThrow(() -> new AssertionError("Missing " + id));
		var cage = new ItemStack(BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse("productivebees:" + item)).orElseThrow());
		cage.setHoverName(Component.literal("Named cage"));
		cage.getOrCreateTag().putInt("decoration", 7);
		var filled = cage.copy();
		var bee = EntityType.BEE.create(level);
		check(bee != null, "Cannot create a bee for " + id);
		BeeCage.captureEntity(bee, filled);
		check(BeeCage.isFilled(filled), "PB did not capture the bee in " + item);
		var before = filled.copy();
		var buffer = new FriendlyByteBuf(Unpooled.buffer());
		try {
			RecipeSerializer.SHAPELESS_RECIPE.toNetwork(buffer, recipe);
			var decoded = RecipeSerializer.SHAPELESS_RECIPE.fromNetwork(id, buffer);
			check(decoded != null && buffer.readableBytes() == 0, "Incomplete network recipe for " + id);
			for (var candidate : java.util.List.of(recipe, decoded)) {
				var emptyInput = grid(cage, new ItemStack(Items.HONEYCOMB), new ItemStack(Items.BOOK));
				var filledInput = grid(filled, new ItemStack(Items.HONEYCOMB), new ItemStack(Items.BOOK));
				check(candidate.matches(emptyInput, level) && !candidate.matches(filledInput, level)
						&& !candidate.matches(grid(cage, new ItemStack(Items.BOOK)), level)
						&& ItemStack.matches(filled, before), "Cage or honeycomb check failed for " + id);
				var result = candidate.assemble(emptyInput, level.registryAccess());
				check(result.getCount() == 1 && BuiltInRegistries.ITEM.getKey(result.getItem()).toString().equals("patchouli:guide_book")
						&& result.hasTag() && result.getTag().getString("patchouli:book").equals("productivebeesgenesis:guide"),
						"Wrong book returned by " + id);
			}
		} finally {
			buffer.release();
		}
	}

	private static TransientCraftingContainer grid(ItemStack... stacks) {
		return new TransientCraftingContainer(null, stacks.length, 1, NonNullList.of(ItemStack.EMPTY, stacks));
	}

	private static void merge(ServerLevel level, boolean apiary) {
		String name = apiary ? "mek_apiary" : "mek_centrifuge";
		var source = apiary ? ModBlocks.MEK_APIARY.get() : ModBlocks.MEK_CENTRIFUGE.get();
		var recipe = (ApiaryShapedRecipe) ForgeRecipeCodecs.decode(JsonParser.parseString("""
				{"type":"productivebeesgenesis:apiary_shaped","pattern":["PP"],
				 "key":{"P":{"item":"productivebeesgenesis:%1$s"}},
				 "result":{"item":"productivebeesgenesis:basic_%1$s_factory"}}
				""".formatted(name)).getAsJsonObject());
		var block = (net.minecraft.world.level.block.EntityBlock) source;
		var tile = block.newBlockEntity(BlockPos.ZERO, source.defaultBlockState());
		var packed = new ItemStack(source);
		tile.saveToItem(packed);
		var second = packed.copy();
		var pair = grid(packed, second);
		check(!recipe.assemble(pair, level.registryAccess()).isEmpty(), "An idle pair failed to merge: " + name);
		var data = second.getTagElement("BlockEntityTag");
		if (apiary) {
			var production = data.getCompound("productivebeesgenesis_output_buffer").getCompound("production");
			check(production.contains("held_groups", Tag.TAG_LIST), "Missing current production format");
			production.getList("held_groups", Tag.TAG_COMPOUND).add(new CompoundTag());
		} else {
			data.putLongArray("productivebeesgenesis_myriad_pending_fluid", new long[]{73});
			check(recipe.assemble(pair, level.registryAccess()).isEmpty(), "Unsettled honey could be discarded");
			data.putLongArray("productivebeesgenesis_myriad_pending_fluid", new long[]{0});
			data.put("productivebeesgenesis_smelting_work", new CompoundTag());
		}
		var before = second.copy();
		check(recipe.assemble(pair, level.registryAccess()).isEmpty() && ItemStack.matches(second, before),
				"Unsettled machine contents were merged or modified: " + name);
	}
}
