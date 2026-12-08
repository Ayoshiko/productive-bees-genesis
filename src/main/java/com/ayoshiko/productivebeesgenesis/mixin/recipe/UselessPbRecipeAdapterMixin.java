package com.ayoshiko.productivebeesgenesis.mixin.recipe;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.datafixers.util.Pair;
import cy.jdkdigital.productivebees.common.recipe.CentrifugeRecipe;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** 兼容直接读取 Productive Bees 流体产物的旧版 Useless 配方适配器。 */
@Pseudo
@Mixin(
		targets = "com.sorrowmist.useless.content.recipe.adapters.productivebees.CentrifugeRecipeAdapter",
		remap = false)
public abstract class UselessPbRecipeAdapterMixin {
	@WrapOperation(
			method = "convertAll",
			at = @At(
					value = "INVOKE",
					target = "Lcy/jdkdigital/productivebees/common/recipe/CentrifugeRecipe;"
							+ "getFluidOutputs()Lcom/mojang/datafixers/util/Pair;"),
			require = 0)
	private Pair<Fluid, Integer> genesis$emptyFluid(
			CentrifugeRecipe recipe,
			Operation<Pair<Fluid, Integer>> original) {
		Pair<Fluid, Integer> fluidOutput = original.call(recipe);
		return fluidOutput == null ? Pair.of(Fluids.EMPTY, 0) : fluidOutput;
	}
}
