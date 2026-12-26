package com.ayoshiko.productivebeesgenesis.port;

import cy.jdkdigital.productivebees.common.block.entity.AdvancedBeehiveBlockEntity;
import cy.jdkdigital.productivebees.common.block.entity.AdvancedBeehiveBlockEntityAbstract;
import cy.jdkdigital.productivebees.init.ModItems;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Item;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandlerModifiable;

import java.util.List;
import java.util.function.Supplier;

/** PB 12 的原生升级与 Genesis 补充的时间 II、稳定性升级。 */
public final class ForgePbUpgrades {
    private ForgePbUpgrades() {}

    public static final Supplier<Item> UPGRADE_CHILD = ModItems.UPGRADE_BREEDING;
    public static final Supplier<Item> UPGRADE_GENE_SAMPLER = ModItems.UPGRADE_BEE_SAMPLER;
    public static final Supplier<Item> UPGRADE_PRODUCTIVITY = ModItems.UPGRADE_PRODUCTIVITY;
    public static final Supplier<Item> UPGRADE_PRODUCTIVITY_2 = ModItems.UPGRADE_PRODUCTIVITY_2;
    public static final Supplier<Item> UPGRADE_PRODUCTIVITY_3 = ModItems.UPGRADE_PRODUCTIVITY_3;
    public static final Supplier<Item> UPGRADE_PRODUCTIVITY_4 = ModItems.UPGRADE_PRODUCTIVITY_4;
    public static final Supplier<Item> UPGRADE_BLOCK = ModItems.UPGRADE_COMB_BLOCK;
    public static final Supplier<Item> UPGRADE_SIMULATOR = ModItems.UPGRADE_SIMULATOR;
    public static final Supplier<Item> UPGRADE_TIME = ModItems.UPGRADE_TIME;
    public static final Supplier<Item> UPGRADE_TIME_2 = () -> com.ayoshiko.productivebeesgenesis.init.ModItems.TIME_2_UPGRADE.get();
    public static final Supplier<Item> UPGRADE_STABILITY = () -> com.ayoshiko.productivebeesgenesis.init.ModItems.STABILITY_UPGRADE.get();

    /** PB 12 的 beeReleasePostAction 会在常规产物之外额外生成幼蜂和基因。 */
    public static boolean hasAdditionalHiveOutputs(AdvancedBeehiveBlockEntity hive) {
        return hive.getUpgradeCount(UPGRADE_CHILD.get()) > 0
                || hive.getUpgradeCount(UPGRADE_GENE_SAMPLER.get()) > 0;
    }

    public static IItemHandlerModifiable inventory(AdvancedBeehiveBlockEntity hive) {
        var inventory = hive.getCapability(ForgeCapabilities.ITEM_HANDLER).orElse(null);
        return inventory instanceof IItemHandlerModifiable modifiable ? modifiable : null;
    }

    public static List<CompoundTag> occupants(AdvancedBeehiveBlockEntityAbstract hive) {
        return hive.getBeeList().stream().map(bee -> {
            var tag = new CompoundTag();
            tag.put("bee", bee.nbt.copy());
            tag.putInt("ticks", bee.ticksInHive);
            tag.putInt("minimum", bee.minOccupationTicks);
            return tag;
        }).toList();
    }
}
