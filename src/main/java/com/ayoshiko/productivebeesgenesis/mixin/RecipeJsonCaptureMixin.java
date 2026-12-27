package com.ayoshiko.productivebeesgenesis.mixin;

import com.ayoshiko.productivebeesgenesis.port.ForgeRecipeCodecs;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraftforge.common.crafting.conditions.ICondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.IdentityHashMap;
import java.util.Map;

@Mixin(RecipeManager.class)
public abstract class RecipeJsonCaptureMixin implements ForgeRecipeCodecs.Sources {
    @Unique
    private final Map<Recipe<?>, JsonObject> genesis$recipeSources = new IdentityHashMap<>();

    @Inject(method = "apply", at = @At("HEAD"))
    private void genesis$beginReload(Map<ResourceLocation, JsonElement> recipes, ResourceManager resources,
            ProfilerFiller profiler, CallbackInfo callback) {
        genesis$recipeSources.clear();
    }

    @WrapOperation(method = "apply", at = @At(value = "INVOKE", remap = false,
            target = "Lnet/minecraft/world/item/crafting/RecipeManager;fromJson(Lnet/minecraft/resources/ResourceLocation;Lcom/google/gson/JsonObject;Lnet/minecraftforge/common/crafting/conditions/ICondition$IContext;)Lnet/minecraft/world/item/crafting/Recipe;"))
    private Recipe<?> genesis$readRecipe(ResourceLocation id, JsonObject json, ICondition.IContext context,
            Operation<Recipe<?>> original) {
        Recipe<?> recipe = original.call(id, json, context);
        if (recipe != null) {
            genesis$recipeSources.put(recipe, json.deepCopy());
        }
        return recipe;
    }

    @Override
    public JsonObject productivebeesgenesis$recipeSource(Recipe<?> recipe) {
        JsonObject source = genesis$recipeSources.get(recipe);
        return source == null ? null : source.deepCopy();
    }

    @Override
    public void productivebeesgenesis$replaceRecipeSources(Map<Recipe<?>, JsonObject> sources) {
        // KubeJS cancels apply at HEAD. Clear the old generation even if its injection ran first.
        genesis$recipeSources.clear();
        sources.forEach((recipe, json) -> genesis$recipeSources.put(recipe, json.deepCopy()));
    }
}
