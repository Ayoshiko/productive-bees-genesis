package com.ayoshiko.productivebeesgenesis.mixin;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerIdentity;
import cy.jdkdigital.productivebees.common.entity.bee.ConfigurableBee;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ConfigurableBee.class)
public abstract class PbBeeIdentityMixin {
	@Unique
	private String productivebeesgenesis$identityFailure;

	@ModifyVariable(method = "setBeeType", at = @At("HEAD"), argsOnly = true, remap = false)
	private String productivebeesgenesis$migrateIdentity(String type) {
		return BeeDesignerIdentity.migrate(type);
	}

	@Inject(method = "getBeeType", at = @At("RETURN"), cancellable = true, remap = false)
	private void productivebeesgenesis$resolveLoadedIdentity(CallbackInfoReturnable<String> callback) {
		String previous = callback.getReturnValue();
		String current = BeeDesignerIdentity.migrate(previous);
		if (!java.util.Objects.equals(previous, current)) {
			callback.setReturnValue(current);
		}
	}

	@Inject(method = "tick", at = @At("HEAD"), cancellable = true)
	private void productivebeesgenesis$holdInvalidIdentity(CallbackInfo callback) {
		ConfigurableBee bee = (ConfigurableBee) (Object) this;
		String original = bee.getEntityData().get(ConfigurableBee.TYPE);
		String failure = BeeDesignerIdentity.failure(original);
		if (failure != null) {
			if (productivebeesgenesis$identityFailure == null) {
				productivebeesgenesis$identityFailure = failure;
				ProductiveBeesGenesis.LOGGER.error("蜜蜂身份迁移未决，保管实体 {} 于 {}，原身份 {}：{}",
						bee.getUUID(), bee.blockPosition(), original, failure);
			}
			callback.cancel();
			return;
		}
		String migrated = BeeDesignerIdentity.migrate(original);
		if (!bee.level().isClientSide && !original.equals(migrated)) {
			bee.setBeeType(migrated);
		}
		if (productivebeesgenesis$identityFailure != null) {
			ProductiveBeesGenesis.LOGGER.info("蜜蜂身份迁移恢复，实体 {} 于 {}，身份 {}；首因 {}",
					bee.getUUID(), bee.blockPosition(), migrated, productivebeesgenesis$identityFailure);
			productivebeesgenesis$identityFailure = null;
		}
	}

	@Inject(method = "getTypeName", at = @At("RETURN"), cancellable = true)
	private void productivebeesgenesis$showIdentityFailure(CallbackInfoReturnable<Component> callback) {
		ConfigurableBee bee = (ConfigurableBee) (Object) this;
		String original = bee.getEntityData().get(ConfigurableBee.TYPE);
		if (BeeDesignerIdentity.failure(original) != null) {
			callback.setReturnValue(callback.getReturnValue().copy().append(Component.literal(" "))
					.append(Component.translatable("designer.status.identity_suspended", original).withStyle(ChatFormatting.RED)));
		}
	}
}
