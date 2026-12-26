package com.ayoshiko.productivebeesgenesis.apiary;

import com.ayoshiko.productivebeesgenesis.port.ForgePbUpgrades;
import net.minecraft.world.item.Item;
import java.util.function.Supplier;

/** Maps PB 13's upgrade vocabulary to PB 12 items and explicit Genesis backports. */
public final class PbUpgradeItems {
    private PbUpgradeItems() {}
    public static final Supplier<Item> UPGRADE_PRODUCTIVITY = ForgePbUpgrades.UPGRADE_PRODUCTIVITY;
    public static final Supplier<Item> UPGRADE_PRODUCTIVITY_2 = ForgePbUpgrades.UPGRADE_PRODUCTIVITY_2;
    public static final Supplier<Item> UPGRADE_PRODUCTIVITY_3 = ForgePbUpgrades.UPGRADE_PRODUCTIVITY_3;
    public static final Supplier<Item> UPGRADE_PRODUCTIVITY_4 = ForgePbUpgrades.UPGRADE_PRODUCTIVITY_4;
    public static final Supplier<Item> UPGRADE_TIME = ForgePbUpgrades.UPGRADE_TIME;
    public static final Supplier<Item> UPGRADE_BLOCK = ForgePbUpgrades.UPGRADE_BLOCK;
    public static final Supplier<Item> UPGRADE_GENE_SAMPLER = ForgePbUpgrades.UPGRADE_GENE_SAMPLER;
    public static final Supplier<Item> UPGRADE_SIMULATOR = ForgePbUpgrades.UPGRADE_SIMULATOR;
    public static final Supplier<? extends Item> UPGRADE_TIME_2 = ForgePbUpgrades.UPGRADE_TIME_2;
    public static final Supplier<? extends Item> UPGRADE_STABILITY = ForgePbUpgrades.UPGRADE_STABILITY;
}
