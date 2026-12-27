package com.ayoshiko.productivebeesgenesis.mixin.recipe;

import com.google.common.collect.ImmutableMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.LinkedHashMap;
import java.util.Map;

/** MBD2 1.0.40 copies only the outer map before merging built-in recipes into Forge's immutable type maps. */
@Pseudo
@Mixin(targets = "com.lowdragmc.mbd2.api.recipe.MBDRecipeType", remap = false)
public abstract class MbdRecipeTypeMixin {
    @Inject(method = "onRecipeManagerLoaded(Ljava/util/Map;)V", at = @At("HEAD"), require = 0)
    private void genesis$prepareDataPackRecipes(Map<RecipeType<?>, Map<ResourceLocation, Recipe<?>>> recipes,
            CallbackInfo callback) {
        RecipeType<?> type = (RecipeType<?>) (Object) this;
        Map<ResourceLocation, Recipe<?>> entries = recipes.get(type);
        if (entries instanceof ImmutableMap<?, ?>) {
            recipes.put(type, new LinkedHashMap<>(entries));
        }
    }
}
