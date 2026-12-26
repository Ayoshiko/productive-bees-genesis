package com.ayoshiko.productivebeesgenesis.client.screen;

import com.ayoshiko.productivebeesgenesis.config.FactoryTierConfigValues;
import com.ayoshiko.productivebeesgenesis.config.FactoryTierKey;
import com.electronwill.nightconfig.core.CommentedConfig;
import net.minecraftforge.common.ForgeConfigSpec;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForgeConfigEditorTest {
    @Test
    void keepsNumericEditsUntilEveryFieldOnThePageIsValid() {
        var builder = new ForgeConfigSpec.Builder();
        builder.push("settings");
        var count = builder.defineInRange("count", 5, 1, 20);
        var power = builder.defineInRange("power", 1L, 1L, Long.MAX_VALUE);
        var rate = builder.defineInRange("rate", 0.25, 0.0, 1.0);
        var spec = builder.pop().build();
        spec.setConfig(CommentedConfig.inMemory());
        var page = new ForgeConfigEdits();
        assertTrue(page.edit(count, "12", spec.getSpec().get(count.getPath())));
        assertTrue(page.edit(power, "9007199254740993", spec.getSpec().get(power.getPath())));
        for (String invalid : List.of("", "NaN", "Infinity", "1.25", "-1")) {
            assertFalse(page.edit(rate, invalid, spec.getSpec().get(rate.getPath())));
            assertFalse(page.apply(spec));
            assertEquals(5, count.get().intValue());
            assertEquals(1L, power.get().longValue());
            assertEquals("12", page.text(count));
            assertEquals(invalid, page.text(rate));
        }
        assertTrue(page.edit(rate, "0.75", spec.getSpec().get(rate.getPath())));
        assertTrue(page.apply(spec));
        assertTrue(page.isEmpty());
        assertEquals(12, count.get().intValue());
        assertEquals(9007199254740993L, power.get().longValue());
        assertEquals(0.75, rate.get().doubleValue());
    }

    @Test
    void stringListsPreserveElementValidationAndMayBeClearedOrCancelled() {
        var builder = new ForgeConfigSpec.Builder();
        var entries = builder.defineListAllowEmpty("names", List.of("existing"),
                element -> element instanceof String name && !name.isBlank());
        var spec = builder.build();
        spec.setConfig(CommentedConfig.inMemory());
        var page = new ForgeConfigEdits();
        ForgeConfigSpec.ValueSpec rule = spec.getSpec().get(entries.getPath());
        assertFalse(page.edit(entries, "a;;b", rule));
        page.clear();
        assertEquals("existing", page.text(entries));
        assertTrue(page.edit(entries, "a; b", rule));
        assertTrue(page.apply(spec));
        assertEquals(List.of("a", "b"), entries.get());
        assertTrue(page.edit(entries, "", rule));
        assertTrue(page.apply(spec));
        assertTrue(entries.get().isEmpty());
    }

    @Test
    void allTierGroupsRoundTripAsIntegersInFixedProcessOrder() {
        var builder = new ForgeConfigSpec.Builder();
        var values = FactoryTierConfigValues.register(builder, "capacity", FactoryTierKey::centrifugeOutputStackDefault);
        var spec = builder.build();
        spec.setConfig(CommentedConfig.inMemory());
        for (String group : FactoryTierKey.configGroups()) {
            var tiers = FactoryTierKey.groupTiers(group);
            ForgeConfigSpec.ValueSpec rule = spec.getSpec().get(group);
            ForgeConfigSpec.ConfigValue<?> value = spec.getValues().get(group);
            List<String> fields = tiers.stream().map(tier -> Integer.toString(tier.parallelProcesses() * 100)).toList();
            var result = ForgeConfigEdits.capacity(group, fields, rule).orElseThrow();
            ForgeConfigEdits.setValidated(value, result);
            for (var tier : tiers) {
                assertEquals(tier.parallelProcesses() * 100, values.get(tier));
            }
            assertTrue(ForgeConfigEdits.capacity(group, fields.subList(1, fields.size()), rule).isEmpty());
        }
        ForgeConfigSpec.ValueSpec rule = spec.getSpec().get("mekanism");
        for (String invalid : List.of("0", "-1", "abc", "2147483648", "8", "8.5")) {
            assertTrue(ForgeConfigEdits.capacity("mekanism", List.of("3", "5", "7", invalid), rule).isEmpty());
        }
        assertEquals(900, values.get(FactoryTierKey.ULTIMATE));
    }
}
