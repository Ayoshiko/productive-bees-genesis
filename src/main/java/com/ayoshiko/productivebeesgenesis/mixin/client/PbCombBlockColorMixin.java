package com.ayoshiko.productivebeesgenesis.mixin.client;

import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerIdentity;
import cy.jdkdigital.productivebees.common.item.CombBlockItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** PB12 exposes this tint function statically, unlike the honeycomb and spawn egg methods. */
@Mixin(value = CombBlockItem.class, remap = false)
public abstract class PbCombBlockColorMixin {
    @ModifyArg(method = "getColor(Lnet/minecraft/world/item/ItemStack;)I", at = @At(value = "INVOKE",
            target = "Lcy/jdkdigital/productivebees/setup/BeeReloadListener;getData(Ljava/lang/String;)Lnet/minecraft/nbt/CompoundTag;"),
            index = 0, require = 1)
    private static String genesis$viewColorIdentity(String type) {
        return BeeDesignerIdentity.migrate(type);
    }
}
