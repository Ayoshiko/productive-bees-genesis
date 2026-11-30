package com.ayoshiko.productivebeesgenesis.recipe;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import cy.jdkdigital.productivebees.common.item.BeeCage;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.GsonHelper;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.common.crafting.IIngredientSerializer;

import java.util.stream.Stream;

/** 蜂笼可有名称等组件，但包含蜜蜂原文时不能作为消耗型合成材料。 */
public final class EmptyBeeCageIngredient extends Ingredient {
	static final ResourceLocation ID = new ResourceLocation(ProductiveBeesGenesis.MOD_ID, "empty_bee_cage");
	static final IIngredientSerializer<EmptyBeeCageIngredient> SERIALIZER = new IIngredientSerializer<>() {
		@Override
		public EmptyBeeCageIngredient parse(FriendlyByteBuf buffer) {
			return new EmptyBeeCageIngredient(buffer.readById(BuiltInRegistries.ITEM));
		}

		@Override
		public EmptyBeeCageIngredient parse(JsonObject json) {
			return new EmptyBeeCageIngredient(BuiltInRegistries.ITEM.get(
					new ResourceLocation(GsonHelper.getAsString(json, "item"))));
		}

		@Override
		public void write(FriendlyByteBuf buffer, EmptyBeeCageIngredient ingredient) {
			buffer.writeId(BuiltInRegistries.ITEM, ingredient.item);
		}
	};
	private final Item item;

	private EmptyBeeCageIngredient(Item item) {
		super(Stream.of(new ItemValue(new ItemStack(item))));
		if (!(item instanceof BeeCage)) {
			throw new JsonSyntaxException("Expected a Productive Bees cage");
		}
		this.item = item;
	}

	@Override
	public boolean test(ItemStack stack) {
		return stack != null && stack.is(item) && !BeeCage.isFilled(stack);
	}

	@Override
	public boolean isSimple() {
		return false;
	}

	@Override
	public JsonElement toJson() {
		JsonObject json = new JsonObject();
		json.addProperty("type", ID.toString());
		json.addProperty("item", BuiltInRegistries.ITEM.getKey(item).toString());
		return json;
	}

	@Override
	public IIngredientSerializer<EmptyBeeCageIngredient> getSerializer() {
		return SERIALIZER;
	}
}
