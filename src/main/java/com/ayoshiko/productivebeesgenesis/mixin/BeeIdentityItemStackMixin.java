package com.ayoshiko.productivebeesgenesis.mixin;

import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerIdentity;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Keep live stacks and their hash keys untouched. Forge copies the item tag in save but retains it in of. */
@Mixin(ItemStack.class)
public abstract class BeeIdentityItemStackMixin {
    @ModifyVariable(method = "of", at = @At("HEAD"), argsOnly = true, require = 1)
    private static CompoundTag genesis$loadBeeIdentity(CompoundTag serialized) {
        return BeeDesignerIdentity.migrateItemNbt(serialized, false);
    }

    @Inject(method = "save", at = @At("RETURN"), require = 1)
    private void genesis$saveBeeIdentity(CompoundTag destination, CallbackInfoReturnable<CompoundTag> callback) {
        if (((ItemStack) (Object) this).hasTag()) {
            BeeDesignerIdentity.migrateItemNbt(callback.getReturnValue(), true);
        }
    }
}
