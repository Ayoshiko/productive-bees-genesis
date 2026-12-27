package com.ayoshiko.productivebeesgenesis.mixin;

import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerIdentity;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import cy.jdkdigital.productivebees.common.item.CombBlockItem;
import cy.jdkdigital.productivebees.common.item.Honeycomb;
import cy.jdkdigital.productivebees.common.item.SpawnEgg;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** PB12 reads EntityTag.type for both the definition lookup and the translated bee name. */
@Mixin({Honeycomb.class, CombBlockItem.class, SpawnEgg.class})
public abstract class PbBeeItemNameMixin {
    @ModifyExpressionValue(method = "getName", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/nbt/CompoundTag;getString(Ljava/lang/String;)Ljava/lang/String;"), require = 2)
    private String genesis$viewItemIdentity(String type) {
        return BeeDesignerIdentity.migrate(type);
    }
}
