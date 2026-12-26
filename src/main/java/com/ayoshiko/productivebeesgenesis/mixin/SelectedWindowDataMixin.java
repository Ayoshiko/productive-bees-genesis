package com.ayoshiko.productivebeesgenesis.mixin;

import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.config.WindowPositionConfigSection;
import com.ayoshiko.productivebeesgenesis.inventory.CustomWindowData;
import mekanism.common.inventory.container.SelectedWindowData;
import mekanism.common.inventory.container.SelectedWindowData.WindowPosition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

/** Keep Genesis window positions independent even when the native Mekanism type and index are identical. */
@Mixin(value = SelectedWindowData.class, remap = false)
public abstract class SelectedWindowDataMixin implements CustomWindowData {

	@Unique
	private String productivebeesgenesis$customSaveName;

	@Override
	public void productivebeesgenesis$setCustomSaveName(String saveName) {
		this.productivebeesgenesis$customSaveName = saveName;
	}

	@Override
	public String productivebeesgenesis$getCustomSaveName() {
		return this.productivebeesgenesis$customSaveName;
	}

	@Unique
	private WindowPositionConfigSection.Entry productivebeesgenesis$settings() {
		return ModConfig.CLIENT_SPEC.isLoaded()
				? ModConfig.CLIENT.windowPositions.getEntry(productivebeesgenesis$customSaveName) : null;
	}

	@Inject(method = "getLastPosition", at = @At("HEAD"), cancellable = true, require = 1)
	private void productivebeesgenesis$getCustomLastPosition(CallbackInfoReturnable<WindowPosition> cir) {
		if (productivebeesgenesis$customSaveName == null) return;
		var entry = productivebeesgenesis$settings();
		cir.setReturnValue(entry == null ? new WindowPosition(Integer.MAX_VALUE, Integer.MAX_VALUE)
				: new WindowPosition(entry.x.get(), entry.y.get()));
	}

	@Inject(method = "updateLastPosition", at = @At("HEAD"), cancellable = true, require = 1)
	private void productivebeesgenesis$updateCustomLastPosition(int x, int y, CallbackInfo ci) {
		if (productivebeesgenesis$customSaveName == null) return;
		// Mekanism 10.4 reports the final x/y on GuiWindow.close. Pin changes are saved separately.
		var entry = productivebeesgenesis$settings();
		if (entry != null) ModConfig.CLIENT.update(Map.of(entry.x, x, entry.y, y));
		ci.cancel();
	}
}
