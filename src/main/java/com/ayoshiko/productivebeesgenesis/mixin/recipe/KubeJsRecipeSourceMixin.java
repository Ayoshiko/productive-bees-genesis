package com.ayoshiko.productivebeesgenesis.mixin.recipe;

import com.ayoshiko.productivebeesgenesis.port.ForgeRecipeCodecs;
import dev.latvian.mods.kubejs.recipe.RecipeJS;
import net.minecraft.world.item.crafting.Recipe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.ref.WeakReference;

/** KubeJS parses recipes in parallel. Keep the result on its own wrapper until the final map exists. */
@Mixin(value = RecipeJS.class, remap = false)
public abstract class KubeJsRecipeSourceMixin implements ForgeRecipeCodecs.CreatedRecipe {
    @Unique private WeakReference<Recipe<?>> genesis$createdRecipe;

    @Inject(method = "createRecipe", at = @At("RETURN"), require = 1)
    private void genesis$rememberRecipe(CallbackInfoReturnable<Recipe<?>> callback) {
        Recipe<?> recipe = callback.getReturnValue();
        genesis$createdRecipe = recipe == null ? null : new WeakReference<>(recipe);
    }

    @Override
    public Recipe<?> productivebeesgenesis$createdRecipe() {
        return genesis$createdRecipe == null ? null : genesis$createdRecipe.get();
    }
}
