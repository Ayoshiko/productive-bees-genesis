package com.ayoshiko.productivebeesgenesis.authoring;

import com.google.gson.JsonObject;
import net.minecraft.SharedConstants;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;

/** Forge datapack paths shared by export, source inspection and activation verification. */
public final class BeeDesignerPackLayout {
	public static final String RECIPE_DIRECTORY = "recipes";
	private static final FileToIdConverter RECIPES = FileToIdConverter.json(RECIPE_DIRECTORY);

	private BeeDesignerPackLayout() {
	}

	public static ResourceLocation recipeFile(ResourceLocation recipe) {
		return RECIPES.idToFile(recipe);
	}

	static String recipePackPath(ResourceLocation recipe) {
		ResourceLocation file = recipeFile(recipe);
		return "data/" + file.getNamespace() + "/" + file.getPath();
	}

	public static boolean isRecipeFile(String path) {
		return path.startsWith(RECIPE_DIRECTORY + "/") && path.endsWith(".json");
	}

	static String metadata(PackType type, String description) {
		JsonObject pack = new JsonObject();
		pack.addProperty("pack_format", SharedConstants.getCurrentVersion().getPackVersion(type));
		pack.addProperty("description", description);
		JsonObject metadata = new JsonObject();
		metadata.add("pack", pack);
		return metadata.toString();
	}
}
