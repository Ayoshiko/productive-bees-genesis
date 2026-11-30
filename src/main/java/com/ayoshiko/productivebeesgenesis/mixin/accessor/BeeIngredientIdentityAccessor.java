package com.ayoshiko.productivebeesgenesis.mixin.accessor;

import cy.jdkdigital.productivebees.compat.jei.ingredients.BeeIngredient;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = BeeIngredient.class, remap = false)
public interface BeeIngredientIdentityAccessor {
	@Accessor("beeType")
	ResourceLocation productivebeesgenesis$originalBeeType();
}
