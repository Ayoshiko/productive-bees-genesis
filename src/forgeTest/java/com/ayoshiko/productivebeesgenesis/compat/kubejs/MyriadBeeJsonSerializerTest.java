package com.ayoshiko.productivebeesgenesis.compat.kubejs;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MyriadBeeJsonSerializerTest {
    @Test void inclusivePbItemThresholdMatchesAllIntegralProbabilities() {
        for (int percent = 0; percent <= 100; percent++) {
            double probability = percent / 100.0;
            String output = "minecraft:flint|" + probability;
            assertEquals(percent, MyriadBeeJsonSerializer.percentage(probability));
            assertEquals(percent - 1, MyriadBeeJsonSerializer.parseChancedOutput(output).get("chance").getAsInt());
            assertEquals(percent - 1, MyriadBeeJsonSerializer.parseBeeProduceResult(output, "test:bee").get("chance").getAsInt());
        }
        assertEquals(99, MyriadBeeJsonSerializer.parseChancedOutput("minecraft:flint").get("chance").getAsInt());
    }

    @Test void invalidNumbersDoNotSilentlyBecomeGuaranteedOutputs() {
        for (String value : List.of("-0.01", "1.01", "Infinity", "-Infinity", "NaN")) {
            String output = "minecraft:flint|" + value;
            assertThrows(IllegalArgumentException.class, () -> MyriadBeeJsonSerializer.parseChancedOutput(output));
            assertThrows(IllegalArgumentException.class, () -> MyriadBeeJsonSerializer.parseBeeProduceResult(output, "test:bee"));
        }
        for (String invalid : List.of("|0.5", " ", "#", "minecraft:flint|0.5|1")) {
            assertThrows(IllegalArgumentException.class, () -> MyriadBeeJsonSerializer.parseChancedOutput(invalid));
        }
    }

    @Test void strictCombNbtOnlyAppliesToTheRealPbComb() {
        var output = MyriadBeeJsonSerializer.parseBeeProduceResult("productivebees:configurable_honeycomb|0.5", "test:bee");
        assertEquals(JsonParser.parseString("""
                {"item":{"type":"forge:nbt","item":"productivebees:configurable_honeycomb",
                         "nbt":{"EntityTag":{"type":"test:bee"}}},"chance":49}
                """), output);
        var unrelated = MyriadBeeJsonSerializer.parseBeeProduceResult("other:configurable_honeycomb", "test:bee");
        assertFalse(unrelated.getAsJsonObject("item").has("nbt"));
        var tag = MyriadBeeJsonSerializer.parseChancedOutput("#c:ingots/iron|0.25");
        assertEquals(JsonParser.parseString("""
                {"item":{"tag":"forge:ingots/iron"},"chance":24}
                """), tag);
    }

    @Test void biomeIdsAndTagsAreNormalizedAndDeduplicatedInOrder() {
        var names = MyriadBeeJsonSerializer.biomeNames(List.of("river", "#c:is_plains", "minecraft:river", "#forge:is_plains"));
        assertEquals(JsonParser.parseString("[\"minecraft:river\",\"#forge:is_plains\"]"), names);
        assertEquals(JsonParser.parseString("[\"minecraft:ocean\"]"), MyriadBeeJsonSerializer.biomeNames("ocean"));
        assertThrows(IllegalArgumentException.class, () -> MyriadBeeJsonSerializer.biomeNames(null));
        assertThrows(IllegalArgumentException.class, () -> MyriadBeeJsonSerializer.biomeNames(List.of("minecraft:plains", 42)));
        assertThrows(IllegalArgumentException.class, () -> MyriadBeeJsonSerializer.biomeNames("#"));
    }

    @Test void missingFishingTagDoesNotBroadenTheRecipeToEveryBiome() {
        var names = MyriadBeeJsonSerializer.biomeNames("#example:absent");
        assertThrows(IllegalArgumentException.class,
                () -> MyriadBeeJsonSerializer.fishingBiomes(names, tag -> List.of()));
    }

    @Test void fishingExpansionUsesOnlyTheCurrentReloadAndKeepsExplicitIds() {
        var names = MyriadBeeJsonSerializer.biomeNames(List.of("#example:coast", "river"));
        var first = MyriadBeeJsonSerializer.fishingBiomes(names, tag -> {
            assertEquals("example:coast", tag.toString());
            return List.of("minecraft:ocean", "minecraft:river");
        });
        var second = MyriadBeeJsonSerializer.fishingBiomes(names, tag -> List.of("minecraft:beach"));
        assertEquals(JsonParser.parseString("[\"minecraft:ocean\",\"minecraft:river\"]"), first);
        assertEquals(JsonParser.parseString("[\"minecraft:beach\",\"minecraft:river\"]"), second);
    }
}
