package com.ayoshiko.productivebeesgenesis.mixin.client;

import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerIdentity;
import cy.jdkdigital.productivebees.common.item.Honeycomb;
import cy.jdkdigital.productivebees.common.item.SpawnEgg;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(value = {Honeycomb.class, SpawnEgg.class}, remap = false)
public abstract class PbBeeItemColorMixin {
    // Honeycomb also has getColor() without an ItemStack. Select only the stack-aware variants.
    @ModifyArg(method = {"getColor(Lnet/minecraft/world/item/ItemStack;I)I", "getColor(ILnet/minecraft/world/item/ItemStack;)I"},
            at = @At(value = "INVOKE",
            target = "Lcy/jdkdigital/productivebees/setup/BeeReloadListener;getData(Ljava/lang/String;)Lnet/minecraft/nbt/CompoundTag;"),
            index = 0, require = 1)
    private String genesis$viewColorIdentity(String type) {
        return BeeDesignerIdentity.migrate(type);
    }
}
