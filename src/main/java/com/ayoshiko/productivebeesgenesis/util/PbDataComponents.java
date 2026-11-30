package com.ayoshiko.productivebeesgenesis.util;

import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerIdentity;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;

/** Productive Bees 12 stores configurable bee identities in the EntityTag. */
public final class PbDataComponents {
    private PbDataComponents() {
    }

    @Nullable
    public static ResourceLocation getBeeType(ItemStack stack) {
        return BeeDesignerIdentity.migrate(rawBeeType(stack));
    }

    @Nullable
    public static ResourceLocation rawBeeType(ItemStack stack) {
        if (stack.isEmpty()) {
            return null;
        }
        var entityTag = stack.getTagElement("EntityTag");
        return entityTag == null || !entityTag.contains("type", net.minecraft.nbt.Tag.TAG_STRING)
                ? null : ResourceLocation.tryParse(entityTag.getString("type"));
    }

    public static void setBeeType(ItemStack stack, ResourceLocation beeType) {
        stack.getOrCreateTagElement("EntityTag").putString("type", beeType.toString());
    }
}
