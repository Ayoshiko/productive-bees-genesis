package com.ayoshiko.productivebeesgenesis.port;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.ayoshiko.productivebeesgenesis.resource.ResourceCentrifugeRecipe;
import com.ayoshiko.productivebeesgenesis.resource.ResourceProductionRecipe;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;

import java.util.Map;

/** Forge 1.20 recipe JSON captured from the serializer that produced the active instance. */
public final class ForgeRecipeCodecs {
    private static final ResourceLocation VALIDATION_ID = new ResourceLocation(ProductiveBeesGenesis.MOD_ID, "designer_validation");

    private ForgeRecipeCodecs() {
    }

    public interface Sources {
        JsonObject productivebeesgenesis$recipeSource(Recipe<?> recipe);
        void productivebeesgenesis$replaceRecipeSources(Map<Recipe<?>, JsonObject> sources);
    }

    /** Implemented only on KubeJS 6's RecipeJS when that optional integration is installed. */
    public interface CreatedRecipe {
        Recipe<?> productivebeesgenesis$createdRecipe();
    }

    public static JsonObject source(RecipeManager manager, Recipe<?> recipe) {
        return ((Sources) manager).productivebeesgenesis$recipeSource(recipe);
    }

    public static Recipe<?> decode(JsonObject recipe) {
        Recipe<?> decoded = RecipeManager.fromJson(VALIDATION_ID, ForgeJsonRecipes.toForge(recipe));
        if (decoded == null) {
            throw new IllegalArgumentException("Recipe serializer rejected the recipe");
        }
        return decoded;
    }

    public static JsonObject encode(RecipeManager manager, Recipe<?> recipe) {
        JsonElement json = source(manager, recipe);
        if (json == null && recipe instanceof ResourceProductionRecipe production) {
            json = ResourceProductionRecipe.CODEC.codec().encodeStart(JsonOps.INSTANCE, production).result().orElse(null);
        } else if (json == null && recipe instanceof ResourceCentrifugeRecipe centrifuge) {
            json = ResourceCentrifugeRecipe.CODEC.codec().encodeStart(JsonOps.INSTANCE, centrifuge).result().orElse(null);
        }
        if (json == null) {
            throw new IllegalArgumentException("Recipe JSON unavailable: " + recipe.getId());
        }
        return ForgeJsonRecipes.toPortable(json.getAsJsonObject());
    }
}
