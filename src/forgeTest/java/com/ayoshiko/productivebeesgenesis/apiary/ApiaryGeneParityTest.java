package com.ayoshiko.productivebeesgenesis.apiary;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiaryGeneParityTest {
    @Test
    void largeBatchesKeepThePerStackGeneBonusAndLongUpgradeRolls() {
        var random = new Random(121);
        long perLevel = 15L * 1_024;
        long total = 0;
        for (int level = BeeProductivityGene.NORMAL; level <= BeeProductivityGene.VERY_HIGH; level++) {
            total += BeeProduceBatchSampler.sampleGeneAdjustedSum(random, 1, 1, perLevel, level);
        }
        assertEquals(153_600L, total);
        long events = (long) Integer.MAX_VALUE + 1;
        long rolls = BeeProduceBatchSampler.sampleRollCount(random, events, 3F);
        assertEquals(3 * events, rolls);
        assertEquals(13 * rolls, BeeProduceBatchSampler.sampleGeneAdjustedSum(random, 4, 4, rolls, 3));
        long omega = BeeProduceBatchSampler.sampleRollCount(random, 4 * perLevel, 11.4F);
        assertTrue(omega >= 44 * perLevel && omega <= 48 * perLevel);
        assertThrows(ArithmeticException.class, () -> BeeProduceBatchSampler.sampleRollCount(random, Long.MAX_VALUE, 2F));
    }

    @Test
    void pb12GenesAndImportedNamesGiveTheSameDayAndWeatherRestrictions() {
        for (int behavior = 0; behavior <= 2; behavior++) {
            for (int weather = 0; weather <= 2; weather++) {
                var bee = new CompoundTag();
                bee.putInt("bee_behavior", behavior);
                bee.putInt("bee_weather_tolerance", weather);
                var imported = new CompoundTag();
                var attributes = importedAttributes(imported);
                attributes.putString("bee_behavior", BeeNbtHelper.geneName(bee, "behavior"));
                attributes.putString("bee_weather_tolerance", BeeNbtHelper.geneName(bee, "weather_tolerance"));
                var traits = BeeWorkConditionEvaluator.readTraits(bee);
                assertEquals(traits, BeeWorkConditionEvaluator.readTraits(imported));
                assertEquals(behavior == 0 ? BeeState.WAITING_DAY_CYCLE : null,
                        BeeWorkConditionEvaluator.blockingState(traits, false, true, false, false));
                assertEquals(behavior == 1 ? BeeState.WAITING_DAY_CYCLE : null,
                        BeeWorkConditionEvaluator.blockingState(traits, false, false, false, false));
                boolean workAtNight = behavior == 1;
                assertEquals(weather == 0 ? BeeState.WAITING_RAIN : null,
                        BeeWorkConditionEvaluator.blockingState(traits, false, workAtNight, true, false));
                assertEquals(weather < 2 ? BeeState.WAITING_THUNDER : null,
                        BeeWorkConditionEvaluator.blockingState(traits, false, workAtNight, true, true));
                assertNull(BeeWorkConditionEvaluator.blockingState(traits, true, true, true, true));
            }
        }
    }

    @Test
    void importedAttributesMatchPb12SamplingProductionAndFeedingWithNoMutationOnRead() {
        var bee = new CompoundTag();
        var attributes = importedAttributes(bee);
        attributes.putString("bee_productivity", "productivity.very_high");
        attributes.putString("bee_endurance", "endurance.strong");
        attributes.putString("bee_temper", "temper.passive");
        attributes.putString("bee_behavior", "behavior.metaturnal");
        attributes.putString("bee_weather_tolerance", "weather_tolerance.rain");
        var expected = new GeneSampleProfile(3, 3, 0, 2, 1);
        assertEquals(expected, GeneSampleProfile.fromBeeData(bee));
        assertEquals(expected.productivity(), BeeProductivityGene.readLevel(bee));
        assertFalse(bee.contains("bee_productivity"));
        var copy = bee.copy();
        BeeNbtHelper.restoreImportedGenes(copy);
        assertEquals(expected, GeneSampleProfile.fromBeeData(copy));
        assertEquals(3, copy.getInt("bee_productivity"));
        assertEquals(3, copy.getInt("bee_endurance"));
        assertEquals(2, copy.getInt("bee_behavior"));
        assertEquals(1, copy.getInt("bee_weather_tolerance"));
        assertTrue(copy.contains("bee_temper"));
        assertEquals(0, copy.getInt("bee_temper"));
        assertFalse(bee.contains("bee_productivity"));
        assertEquals("endurance.strong", BeeNbtHelper.geneName(copy, "endurance"));
    }

    @Test
    void nativeGenesOverrideStaleImportedNamesAndWrongAttributeFamiliesFallBack() {
        var bee = new CompoundTag();
        var attributes = importedAttributes(bee);
        attributes.putString("bee_productivity", "productivity.normal");
        attributes.putString("bee_endurance", "temper.hostile");
        attributes.putString("bee_temper", "behavior.metaturnal");
        attributes.putString("bee_weather_tolerance", "weather_tolerance.any");
        bee.putByte("bee_productivity", (byte) 2);
        bee.putInt("bee_behavior", 17);
        var expected = new GeneSampleProfile(2, 0, 1, 0, 2);
        assertEquals(expected, GeneSampleProfile.fromBeeData(bee));
        assertEquals(2, BeeProductivityGene.readLevel(bee));
        BeeNbtHelper.restoreImportedGenes(bee);
        assertEquals(2, bee.getInt("bee_productivity"));
        assertEquals(17, bee.getInt("bee_behavior"));
        assertEquals(expected, GeneSampleProfile.fromBeeData(bee));
    }

    @Test
    void allNativeGeneValuesRoundTripThroughThePb12NameTable() {
        for (var attribute : GeneAttribute.values()) {
            if (attribute == GeneAttribute.TYPE) continue;
            for (int value = 0; value <= attribute.maxValue; value++) {
                var nativeBee = new CompoundTag();
                var key = "bee_" + attribute.key;
                nativeBee.putInt(key, value);
                var name = BeeNbtHelper.geneName(nativeBee, attribute.key);
                assertTrue(name.startsWith(attribute.key + "."), name);
                var imported = new CompoundTag();
                importedAttributes(imported).putString(key, name);
                assertEquals(value, GeneSampleProfile.fromBeeData(imported).value(attribute), name);
                assertEquals(attribute == GeneAttribute.TEMPER ? 3 - value : value,
                        GeneAttributeRanking.desirability(attribute, value));
            }
        }
    }

    private static CompoundTag importedAttributes(CompoundTag bee) {
        var attachments = new CompoundTag();
        var attributes = new CompoundTag();
        attachments.put("productivebees:attributes_handler", attributes);
        bee.put("neoforge:attachments", attachments);
        return attributes;
    }
}
