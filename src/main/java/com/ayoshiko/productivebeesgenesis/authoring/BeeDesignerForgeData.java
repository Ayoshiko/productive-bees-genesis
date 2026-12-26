package com.ayoshiko.productivebeesgenesis.authoring;

import com.ayoshiko.productivebeesgenesis.port.ForgeBeeDefinition;
import com.ayoshiko.productivebeesgenesis.port.ForgeItemStackCodec;
import com.ayoshiko.productivebeesgenesis.port.ForgeJsonRecipes;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;

/** 工程保留可编辑格式。PB 12 专有的字段只在数据包读写边界转换。 */
final class BeeDesignerForgeData {
	private BeeDesignerForgeData() {
	}

	static JsonObject portableDefinition(String raw) {
		return ForgeBeeDefinition.portableDefinition(JsonParser.parseString(raw).getAsJsonObject());
	}

	static JsonObject nativeDefinition(JsonObject definition) {
		JsonObject result = ForgeBeeDefinition.nativeDefinition(definition);
		ForgeJsonRecipes.normalizeConditions(result);
		return result;
	}

	static boolean matchesDefinition(JsonObject definition, String raw) {
		JsonObject loaded = JsonParser.parseString(raw).getAsJsonObject();
		// 既有修订和只读万象定义可能仍使用具名基因。
		return definition.equals(loaded) || nativeDefinition(definition).equals(loaded);
	}

	static JsonObject portableRecipe(JsonObject source) {
		String type = BeeDesignerDocument.text(source, "type", "");
		JsonObject input = source;
		if (type.equals("productivebees:bottler") || type.startsWith("minecraft:crafting_")
				|| type.equals("productivebees:item_conversion")) {
			input = source.deepCopy();
			if (type.equals("productivebees:bottler")) {
				input.add("ingredient", input.remove("input"));
				input.add("result", input.remove("output"));
				if (input.get("fluid") instanceof JsonObject fluid) {
					// PB 12 的反序列化器只读取顶层 amount，缺省为 250 mB。
					if (input.has("amount")) fluid.add("amount", input.remove("amount"));
					else fluid.addProperty("amount", 250);
				}
			}
			if (input.get("result") instanceof JsonObject stack) {
				portableStack(stack);
			}
		}
		JsonObject recipe = ForgeJsonRecipes.toPortable(input);
		recipe.remove("productivebeesgenesis:designer_recipe");
		boolean world = BeeDesignerWorldConversions.supports(type);
		if (world && recipe.has("bee")) {
			// PB 12 优先读取单数 bee。编辑和退役必须只保留一组实际所有者。
			JsonArray bees = new JsonArray();
			bees.add(recipe.remove("bee"));
			recipe.add("bees", bees);
		}
		if ((world || type.equals("productivebees:bee_conversion")) && recipe.has("chance")) {
			int threshold = recipe.get("chance").getAsInt();
			recipe.addProperty("chance", Math.max(0, Math.min(1, (threshold + (world ? 1.0 : 0.0)) / 100)));
		}
		if (type.equals("productivebees:bee_breeding")) {
			recipe.addProperty("offspring", breedingChild(recipe));
		} else if (type.equals("productivebees:bee_spawning")) {
			JsonArray results = new JsonArray();
			for (var result : recipe.getAsJsonArray("results")) {
				JsonObject entry = result.getAsJsonObject();
				if (entry.size() != 1 || !entry.has("bee")) {
					throw new IllegalArgumentException("Unsupported bee spawning result: " + entry);
				}
				results.add(entry.get("bee"));
			}
			recipe.add("results", results);
		}
		return recipe;
	}

	// PB 12 只取 offspring[0]。拒绝无法无损写回的多子代，兼容旧工程里的单元素数组。
	private static String breedingChild(JsonObject recipe) {
		JsonElement child = recipe.get("offspring");
		if (child instanceof JsonArray children && children.size() == 1) child = children.get(0);
		if (child == null || !child.isJsonPrimitive() || !child.getAsJsonPrimitive().isString()
				|| child.getAsString().isBlank() || ResourceLocation.tryParse(child.getAsString()) == null) {
			throw new IllegalArgumentException("PB 12 breeding requires one offspring bee ID");
		}
		return child.getAsString();
	}

	/** 结果栈的 EntityTag 与蜂巢材料的 bee_type 成分不同。离线导入也不能依赖当前实例的物品注册表。 */
	static void portableStack(JsonObject stack) {
		if (stack.has("item")) stack.add("id", stack.remove("item"));
		CompoundTag nbt = new CompoundTag();
		if (stack.has("tag")) nbt.merge(ForgeItemStackCodec.tag(stack.remove("tag")));
		if (stack.has("nbt")) nbt.merge(ForgeItemStackCodec.tag(stack.remove("nbt")));
		if (stack.has("components")) nbt.merge(ForgeItemStackCodec.components(stack.getAsJsonObject("components")));
		if (nbt.isEmpty()) return;
		JsonObject components = new JsonObject();
		if (nbt.contains("EntityTag", Tag.TAG_COMPOUND)) {
			components.add("minecraft:entity_data", CompoundTag.CODEC.encodeStart(JsonOps.INSTANCE, nbt.getCompound("EntityTag"))
					.getOrThrow(false, message -> {}));
			nbt.remove("EntityTag");
		}
		if (!nbt.isEmpty()) components.addProperty("minecraft:custom_data", nbt.toString());
		stack.add("components", components);
	}

	static JsonObject nativeRecipe(JsonObject source) {
		JsonObject recipe = ForgeJsonRecipes.toForge(source);
		String type = BeeDesignerDocument.text(recipe, "type", "");
		boolean world = BeeDesignerWorldConversions.supports(type);
		if (world && recipe.has("bee")) {
			throw new IllegalArgumentException("designer.error.conversion_bees");
		}
		if ((world || type.equals("productivebees:bee_conversion")) && recipe.has("chance")) {
			double chance = recipe.get("chance").getAsDouble();
			if (!Double.isFinite(chance) || chance < 0 || chance > 1) {
				throw new IllegalArgumentException("designer.error.field_range|chance|0|1");
			}
			// PB 12 的环境转化判定 roll <= chance，蜂种转化判定 roll < chance。
			recipe.addProperty("chance", (int) Math.round(chance * 100) - (world ? 1 : 0));
		}
		if (type.equals("productivebees:bee_breeding")) {
			JsonArray offspring = new JsonArray();
			offspring.add(breedingChild(recipe));
			recipe.add("offspring", offspring);
		} else if (type.equals("productivebees:bee_spawning")) {
			JsonArray results = new JsonArray();
			for (JsonElement bee : recipe.getAsJsonArray("results")) {
				JsonObject entry = new JsonObject();
				entry.add("bee", bee);
				results.add(entry);
			}
			recipe.add("results", results);
			if (recipe.get("biomes") instanceof JsonArray biomes) {
				if (biomes.size() != 1) throw new IllegalArgumentException("PB 12 spawning requires one biome tag");
				recipe.add("biomes", biomes.get(0));
			}
		} else if (type.equals("productivebees:bee_fishing") && recipe.has("biomes")) {
			JsonArray biomes = new JsonArray();
			if (recipe.get("biomes") instanceof JsonArray values) biomes.addAll(values);
			else biomes.add(recipe.get("biomes"));
			for (JsonElement biome : biomes) {
				if (!biome.isJsonPrimitive() || ResourceLocation.tryParse(biome.getAsString()) == null) {
					throw new IllegalArgumentException("PB 12 fishing requires biome IDs: " + biome);
				}
			}
			recipe.add("biomes", biomes);
		} else if (type.equals("productivebees:bottler")) {
			recipe.add("input", recipe.remove("ingredient"));
			recipe.add("output", recipe.remove("result"));
			if (recipe.get("fluid") instanceof JsonObject fluid && fluid.has("amount")) {
				recipe.add("amount", fluid.remove("amount"));
			}
		}
		return recipe;
	}

	static Recipe<?> decode(String id, JsonObject source) {
		Recipe<?> recipe = RecipeManager.fromJson(new ResourceLocation(id), nativeRecipe(source));
		if (recipe == null) throw new IllegalArgumentException("Recipe serializer rejected the recipe: " + id);
		return recipe;
	}
}
