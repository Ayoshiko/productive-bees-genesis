package com.ayoshiko.productivebeesgenesis.resource;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResourceRollPlanParityTest {
    @Test
    void preparedSamplesRejectNegativeCyclesAndNeverCreditAnIncompleteCycle() {
        for (double chance : new double[]{1, 0.5}) {
            var output = new ResourceProductionRecipe.Output(ResourceTypes.FE, 17, chance);
            var plan = new ResourceRollPlan(List.of(output), 3, 2, 43);
            var reservation = plan.maximumExact(1);
            assertThrows(IllegalArgumentException.class, () -> plan.samplePrepared(-1, 43, reservation));
            assertEquals(new ResourceRollPlan.Sample(Map.of(), 0), plan.samplePrepared(0, 43, reservation));
        }
    }

    @Test
    void stackedCyclesPreserveLongAndExactEmcAmountsWithOneGeneBonus() {
        var emc = BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE);
        var plan = new ResourceRollPlan(List.of(
                new ResourceProductionRecipe.Output(ResourceTypes.EMC, emc, 1),
                new ResourceProductionRecipe.Output(ResourceTypes.FE, 7, 1),
                new ResourceProductionRecipe.Output(ResourceTypes.FE, 5, 1),
                new ResourceProductionRecipe.Output(ResourceTypes.SOURCE, 9, 0)), 3, 2, 43);
        var prepared = plan.samplePrepared(8, 43, plan.maximumExact(8));
        assertEquals(24, prepared.rolls());
        assertEquals(Map.of(ResourceTypes.EMC, emc.multiply(BigInteger.valueOf(72)),
                ResourceTypes.FE, BigInteger.valueOf(864)), prepared.exactAmounts());
        assertEquals(plan.sampleWithRolls(8, 43), prepared);
    }

    @Test
    void fractionalAndChanceOutputsUseTheSameSeedAndRoundsAsDirectSampling() {
        var plan = new ResourceRollPlan(List.of(
                new ResourceProductionRecipe.Output(ResourceTypes.FE, 1, 1),
                new ResourceProductionRecipe.Output(ResourceTypes.AIR, 2, 1),
                new ResourceProductionRecipe.Output(ResourceTypes.SOURCE, 1, 0.5)), 1.5, 0, 2);
        for (long cycles : new long[]{7, 1_024}) {
            var maximum = plan.maximumExact(cycles);
            for (long seed = 0; seed < 8; seed++) {
                var prepared = plan.samplePrepared(cycles, seed, maximum);
                assertEquals(plan.sampleWithRolls(cycles, seed), prepared);
                assertTrue(prepared.rolls() >= cycles && prepared.rolls() <= 2 * cycles);
                assertEquals(prepared.rolls(), prepared.amounts().get(ResourceTypes.FE).longValue());
                assertEquals(2 * prepared.rolls(), prepared.amounts().get(ResourceTypes.AIR).longValue());
                assertTrue(prepared.amounts().getOrDefault(ResourceTypes.SOURCE, 0L) <= prepared.rolls());
            }
        }
    }
}
