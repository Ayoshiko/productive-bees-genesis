package com.ayoshiko.productivebeesgenesis.client.screen.authoring;

import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DesignerBeeModelsForgeTest {
	@Test
	void selectingAnIngredientRemovesTheBlockStateThatPb12WouldPrefer() {
		JsonObject document = BeeDesignerDocument.create("review:amber");
		String id = BeeDesignerDocument.addRecipe(document, "productivebees:block_conversion");
		var recipe = document.getAsJsonObject("recipes").getAsJsonObject(id);
		var original = recipe.deepCopy();
		DesignerConversionFields.selectBlockInput(recipe, true);
		assertFalse(recipe.has("from"));
		assertEquals("minecraft:copper_block", recipe.getAsJsonObject("input").get("item").getAsString());
		recipe.getAsJsonObject("input").addProperty("item", "minecraft:iron_block");
		DesignerConversionFields.selectBlockInput(recipe, true);
		assertEquals("minecraft:iron_block", recipe.getAsJsonObject("input").get("item").getAsString());
		DesignerConversionFields.selectBlockInput(recipe, false);
		assertEquals(original, recipe);
	}

	@Test
	void pb12PreviewUsesTheBundledColoredLayersWithoutAnEntityOrRenderer() {
		assertFalse(DesignerBeeModels.supportsGeckoModels());
		for (String model : List.of("default", "thicc", "default_crystal", "default_foliage", "default_shell")) {
			var layers = DesignerBeeModels.coloredLayers(model);
			assertEquals(switch (model) {
				case "default_crystal" -> 4;
				case "default_foliage", "default_shell" -> 3;
				default -> 2;
			}, layers.size(), model);
			for (var layer : layers) {
				String path = "/assets/" + layer.getNamespace() + "/" + layer.getPath();
				assertNotNull(getClass().getResource(path), path);
			}
		}
	}

	@Test
	void matchedModelTexturesExistAndSwitchingDoesNotReplaceCustomArt() {
		var definition = new JsonObject();
		for (String model : List.of("tiny", "elvis", "small", "slim", "translucent_with_center")) {
			DesignerBeeModels.select(definition, model);
			assertEquals(model, DesignerBeeModels.selected(definition));
			String path = "/assets/" + definition.get("beeTexture").getAsString().replace(':', '/') + ".png";
			assertNotNull(getClass().getResource(path), path);
		}
		definition.addProperty("beeTexture", "review:textures/amber");
		DesignerBeeModels.select(definition, "default_crystal");
		assertEquals("review:textures/amber", definition.get("beeTexture").getAsString());
	}
}
