package com.ayoshiko.productivebeesgenesis.mixin;

import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerIdentity;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerLifecycle;
import cy.jdkdigital.productivebees.common.entity.bee.ConfigurableBee;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Ingredient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** PB12 展示与取回也会读 getBeeType，身份未决时在工作入口阻止繁殖、采蜜和转化。 */
@Mixin(ConfigurableBee.class)
public abstract class DesignerRetiredBeeMixin {

	@Unique
	private boolean productivebeesgenesis$designerWorkDisabled() {
		String type = ((ConfigurableBee) (Object) this).getBeeType();
		return BeeDesignerIdentity.failure(type) != null || BeeDesignerLifecycle.deleted(ResourceLocation.tryParse(type));
	}

	@Inject(method = {"canSelfBreed", "isFlowerItem", "isFlowerBlock"}, remap = false, at = @At("HEAD"), cancellable = true)
	private void productivebeesgenesis$retiredWork(CallbackInfoReturnable<Boolean> result) {
		if (productivebeesgenesis$designerWorkDisabled()) {
			result.setReturnValue(false);
		}
	}

	@Inject(method = "isFlowerValid", at = @At("HEAD"), cancellable = true)
	private void productivebeesgenesis$retiredFlower(CallbackInfoReturnable<Boolean> result) {
		if (productivebeesgenesis$designerWorkDisabled()) {
			result.setReturnValue(false);
		}
	}

	@Inject(method = "getBreedingIngredient", remap = false, at = @At("HEAD"), cancellable = true)
	private void productivebeesgenesis$retiredBreedingItem(CallbackInfoReturnable<Ingredient> result) {
		if (productivebeesgenesis$designerWorkDisabled()) {
			result.setReturnValue(Ingredient.EMPTY);
		}
	}

	@Inject(method = "postPollinate", remap = false, at = @At("HEAD"), cancellable = true)
	private void productivebeesgenesis$retiredPollination(CallbackInfo result) {
		if (productivebeesgenesis$designerWorkDisabled()) {
			result.cancel();
		}
	}
}
