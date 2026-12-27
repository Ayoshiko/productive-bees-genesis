package com.ayoshiko.productivebeesgenesis.mixin;

import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerIdentity;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import cy.jdkdigital.productivebees.common.item.BeeCage;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = BeeCage.class, remap = false)
public abstract class PbBeeCageIdentityMixin {
    @ModifyReturnValue(method = "getBeeType", at = @At("RETURN"), require = 1)
    private static String genesis$viewCageIdentity(String type, ItemStack stack) {
        return type != null && "productivebees:configurable_bee".equals(stack.getTag().getString("entity"))
                ? BeeDesignerIdentity.migrate(type) : type;
    }
}
