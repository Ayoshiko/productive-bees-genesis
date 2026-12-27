package com.ayoshiko.productivebeesgenesis.mixin;

import com.ayoshiko.productivebeesgenesis.CollectValidUpgradesEventHandler;
import cy.jdkdigital.productivelib.common.block.entity.InventoryHandlerHelper;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = InventoryHandlerHelper.UpgradeHandler.class, remap = false)
public abstract class PbUpgradeHandlerMixin extends InventoryHandlerHelper.BlockEntityItemStackHandler {
    protected PbUpgradeHandlerMixin(int size) {
        super(size);
    }

    // ManualSlotItemHandler checks this before isItemValid. Forge insertion uses the same predicate.
    @Inject(method = "isInputSlotItem", at = @At("HEAD"), cancellable = true)
    private void productivebeesgenesis$validateFunctionalUpgrade(int slot, ItemStack stack,
            CallbackInfoReturnable<Boolean> cir) {
        Boolean valid = CollectValidUpgradesEventHandler.nativeUpgradeValidity(blockEntity, stack);
        if (valid != null) cir.setReturnValue(valid);
    }

    @Override
    protected int getStackLimit(int slot, ItemStack stack) {
        return CollectValidUpgradesEventHandler.nativeUpgradeValidity(blockEntity, stack) != null
                ? 1 : super.getStackLimit(slot, stack);
    }
}
