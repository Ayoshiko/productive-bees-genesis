package com.ayoshiko.productivebeesgenesis;

import com.ayoshiko.productivebeesgenesis.init.ModItems;
import com.ayoshiko.productivebeesgenesis.apiary.IPbUpgradeProvider;
import com.ayoshiko.productivebeesgenesis.util.EssenceConversionUpgradeHelper;
import com.ayoshiko.productivebeesgenesis.util.RawOreSmeltingUpgradeHelper;
import com.ayoshiko.productivebeesgenesis.util.UselessByproductUpgradeHelper;
import cy.jdkdigital.productivebees.common.block.entity.AdvancedBeehiveBlockEntity;
import cy.jdkdigital.productivebees.common.block.entity.CentrifugeBlockEntity;
import cy.jdkdigital.productivelib.common.block.entity.UpgradeableBlockEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

/** PB 12 has no CollectValidUpgradesEvent; its handler mixin calls this predicate. */
public final class CollectValidUpgradesEventHandler {
    private CollectValidUpgradesEventHandler() {}

    /** PB 12 accepts any AbstractUpgradeItem. Only our functional items need narrowing. */
    @Nullable public static Boolean nativeUpgradeValidity(BlockEntity machine, ItemStack stack) {
        if (machine instanceof IPbUpgradeProvider || !(machine instanceof UpgradeableBlockEntity)) return null;
        boolean centrifuge = machine instanceof CentrifugeBlockEntity;
        boolean supported = centrifuge || machine instanceof AdvancedBeehiveBlockEntity;
        if (stack.is(ModItems.BYPRODUCT_DESTRUCTION_UPGRADE.get()))
            return supported && !UselessByproductUpgradeHelper.hasUpgrade(machine);
        if (stack.is(ModItems.ESSENCE_CONVERSION_UPGRADE.get()))
            return supported && !EssenceConversionUpgradeHelper.hasUpgrade(machine);
        if (stack.is(ModItems.RAW_ORE_SMELTING_UPGRADE.get()))
            return centrifuge && !RawOreSmeltingUpgradeHelper.hasUpgrade(machine);
        if (stack.is(ModItems.GENE_TYPE_ONLY_UPGRADE.get()) || stack.is(ModItems.GENE_FULL_PURITY_UPGRADE.get()))
            return false;
        return null;
    }

    /** ProductiveLib 0.0.4 ignores the insertion remainder and consumes even rejected upgrades. */
    public static int installNative(UpgradeableBlockEntity machine, ItemStack stack) {
        if (!machine.acceptsUpgrades()) return 0;
        var slots = machine.getUpgradeHandler().resolve().orElse(null);
        if (slots == null) return 0;
        for (int index = 0; index < slots.getSlots(); index++) {
            if (slots.getStackInSlot(index).isEmpty() && slots.insertItem(index, stack.copyWithCount(1), false).isEmpty()) {
                return 1;
            }
        }
        return 0;
    }
}
