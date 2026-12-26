package com.ayoshiko.productivebeesgenesis.apiary;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import cy.jdkdigital.productivebees.ProductiveBeesConfig;
import mekanism.api.math.FloatingLong;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiaryProductionParityTest {
    @Test
    void resourcePlansExpireWhenGenesUpgradesFlowersOrRecipesChange() {
        var bee = new CompoundTag();
        bee.putInt("bee_productivity", 1);
        var slot = new BeeSlot();
        slot.setBeeData(bee);
        var initial = new ApiaryBatchUpgradeSnapshot(1, false, false, 2F, false, false, false, false, false, false);
        var upgraded = new ApiaryBatchUpgradeSnapshot(1, true, false, 2F, false, false, false, false, false, false);
        long version = ProductiveBeesGenesis.RECIPE_VERSION.get();
        var prepared = new ApiaryResourceProduction.Prepared(null, null, slot.getBeeData(), initial, 42, version);
        assertTrue(prepared.valid(initial, 42, slot));
        assertFalse(prepared.valid(upgraded, 42, slot));
        assertFalse(prepared.valid(initial, 43, slot));
        assertFalse(new ApiaryResourceProduction.Prepared(null, null, slot.getBeeData(), initial, 42, version - 1)
                .valid(initial, 42, slot));
        assertEquals(1, slot.getProductivityLevel());
        assertEquals(1, slot.getGeneSampleProfile().productivity());
        var fed = bee.copy();
        fed.putInt("bee_productivity", 3);
        slot.setBeeData(fed);
        assertFalse(prepared.valid(initial, 42, slot));
        assertEquals(3, slot.getProductivityLevel());
        assertEquals(3, slot.getGeneSampleProfile().productivity());
    }

    @Test
    void fractionalFeCostCannotMakeAcceleratedWorkFreeOrRoundTheAvailableBalanceUp() {
        var fraction = FloatingLong.create(0, (short) 1);
        assertEquals(1, ApiaryEnergyMath.calculateBeeEnergyCost(fraction, false));
        assertEquals(0, ApiaryEnergyMath.calculateBeeEnergyCost(fraction, true));
        assertEquals(0, ApiaryEnergyMath.calculateBeeEnergyCost(FloatingLong.ZERO, false));
        assertEquals(3, ApiaryEnergyMath.calculateBeeEnergyCost(FloatingLong.create(3), false));
        assertEquals(Long.MAX_VALUE, ApiaryEnergyMath.calculateBeeEnergyCost(FloatingLong.MAX_VALUE, false));
        var perTick = ApiaryEnergyMath.calculateBeeEnergyCost(FloatingLong.create(2, (short) 1), false);
        assertEquals(3, perTick);
        var allocation = ApiaryEnergyMath.allocateBeeTicks(11, perTick, 1, 256);
        assertEquals(3, allocation.ticksPerBee());
        assertEquals(9, allocation.energyUsed());
    }

    @Test
    void resourceBackpressureChargesOnlyNewWorkAndKeepsAlreadyPaidCycles() {
        assertEquals(new ResourceProgressPlan(0, 0, 27), ResourceProgressPlan.plan(27, 10, 256, 0));
        assertEquals(new ResourceProgressPlan(0, 2, 7), ResourceProgressPlan.plan(27, 10, 256, 2));
        assertEquals(new ResourceProgressPlan(3, 1, 0), ResourceProgressPlan.plan(7, 10, 256, 1));
        assertEquals(new ResourceProgressPlan(1, 0, 8), ResourceProgressPlan.plan(7, 10, 1, 1));
        assertEquals(new ResourceProgressPlan(Integer.MAX_VALUE, 4_294_967_294L, 0),
                ResourceProgressPlan.plan(Integer.MAX_VALUE, 1, Integer.MAX_VALUE, Long.MAX_VALUE));
    }

    @Test
    void forgeUpgradeDefaultsMatchPb12AndKeepTheBackportedStabilitySeparate() {
        var config = ProductiveBeesConfig.UPGRADES;
        assertEquals(config.timeBonus.getDefault().floatValue(), PbUpgradeConfig.timeBonus());
        assertEquals(config.productivityMultiplier.getDefault().floatValue(), PbUpgradeType.PRODUCTIVITY.getDefaultProductivityFactor());
        assertEquals(config.productivityMultiplier2.getDefault().floatValue(), PbUpgradeType.PRODUCTIVITY_2.getDefaultProductivityFactor());
        assertEquals(config.productivityMultiplier3.getDefault().floatValue(), PbUpgradeType.PRODUCTIVITY_3.getDefaultProductivityFactor());
        assertEquals(config.productivityMultiplier4.getDefault().floatValue(), PbUpgradeType.PRODUCTIVITY_4.getDefaultProductivityFactor());
        assertEquals(0.15F, PbUpgradeConfig.stabilityChanceIncrease());
    }

    @Test
    void acceleratedWorkChargesAllocatedTicksAndKeepsTheRemainderAcrossStackedCycles() {
        var slot = new BeeSlot();
        slot.setBaseMinOccupationTicks(20);
        slot.setTicksInHive(8);
        int[] paid = {2, 3};
        long cost = ApiaryProgressAdvancer.advance(slot, 1, 25, 1, 0.5F, false, 7, 4, 1_200, null, paid);
        assertEquals(175, cost);
        assertEquals(10, slot.getMinOccupationTicks());
        assertEquals(3, slot.getTicksInHive());
        assertEquals(0.3F, slot.getProgress());
        assertArrayEquals(new int[]{2, 15}, paid);

        cost = ApiaryProgressAdvancer.advance(slot, 1, 7, 2, 0.5F, false, 7, 4, 1_200, null, paid);
        assertEquals(49, cost);
        assertEquals(10, slot.getMinOccupationTicks());
        assertEquals(0, slot.getTicksInHive());
        assertEquals(0F, slot.getProgress());
        assertArrayEquals(new int[]{2, 19}, paid);
    }

    @Test
    void partialEnergyStaysWithinTheSharedBudgetAndCreativeWorkCostsNothing() {
        var allocation = ApiaryEnergyMath.allocateBeeTicks(78, 7, 3, 256);
        assertEquals(3, allocation.ticksPerBee());
        assertEquals(2, allocation.beesWithExtraTick());
        assertEquals(77, allocation.energyUsed());
        var slot = new BeeSlot();
        int[] paid = {0};
        long cost = ApiaryProgressAdvancer.advance(slot, 0, 256, 1, 1F, true,
                ApiaryEnergyMath.calculateBeeEnergyCost(7, true), 2, 1_200, null, paid);
        assertEquals(0, cost);
        assertEquals(512, paid[0]);
        assertEquals(1, slot.getMinOccupationTicks());
    }

    @Test
    void failedSlotAndRedstoneStopDoNotLeaveGhostWorkingBees() {
        var active = new ApiaryBeeActivationCounter(3);
        active.onBeeActivated(1);
        active.onBeeActivated(1);
        active.onBeeActivated(2);
        assertEquals(2, active.getWorkingCount());
        active.onBeeDeactivated(1);
        active.onBeeDeactivated(1);
        assertTrue(active.hasActiveBee());
        assertEquals(1, active.getWorkingCount());
        active.deactivateAll();
        active.deactivateAll();
        assertFalse(active.hasActiveBee());
        active.onBeeActivated(2);
        assertEquals(1, active.getWorkingCount());
    }
}
