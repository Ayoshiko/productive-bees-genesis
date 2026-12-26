package com.ayoshiko.productivebeesgenesis.client.screen;

import com.ayoshiko.productivebeesgenesis.config.FactoryTierOrderingValidator;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Retains in-progress text on resize and validates the whole page before changing any config value. */
final class ForgeConfigEdits {
    private final Map<ForgeConfigSpec.ConfigValue<?>, String> drafts = new LinkedHashMap<>();

    boolean isEmpty() {
        return drafts.isEmpty();
    }

    void clear() {
        drafts.clear();
    }

    String text(ForgeConfigSpec.ConfigValue<?> value) {
        return drafts.getOrDefault(value, format(value.get()));
    }

    private static String format(Object value) {
        if (value instanceof List<?> list) {
            return String.join(";", list.stream().map(String::valueOf).toList());
        }
        return String.valueOf(value);
    }

    boolean edit(ForgeConfigSpec.ConfigValue<?> value, String text, ForgeConfigSpec.ValueSpec rule) {
        if (format(value.get()).equals(text)) {
            drafts.remove(value);
            return true;
        }
        drafts.put(value, text);
        return parse(rule, text).isPresent();
    }

    boolean apply(ForgeConfigSpec spec) {
        return apply(spec, null, null);
    }

    boolean apply(ForgeConfigSpec spec, ForgeConfigSpec.ConfigValue<?> extra, Object selected) {
        Map<ForgeConfigSpec.ConfigValue<?>, Object> changes = new LinkedHashMap<>();
        for (var entry : drafts.entrySet()) {
            var value = entry.getKey();
            ForgeConfigSpec.ValueSpec rule = spec.getSpec().get(value.getPath());
            var result = parse(rule, entry.getValue());
            if (result.isEmpty()) {
                return false;
            }
            changes.put(value, result.get());
        }
        if (extra != null) changes.put(extra, selected);
        if (spec == ModConfig.CLIENT_SPEC) {
            if (!ModConfig.CLIENT.update(changes)) return false;
        } else {
            changes.forEach(ForgeConfigEdits::setValidated);
        }
        clear();
        return true;
    }

    @SuppressWarnings("unchecked")
    static void setValidated(ForgeConfigSpec.ConfigValue<?> value, Object parsed) {
        ((ForgeConfigSpec.ConfigValue<Object>) value).set(parsed);
    }

    private static Optional<Object> parse(ForgeConfigSpec.ValueSpec rule, String text) {
        Object type = rule.getDefault();
        Object parsed;
        try {
            if (type instanceof Integer) {
                parsed = Integer.valueOf(text.trim());
            } else if (type instanceof Long) {
                parsed = Long.valueOf(text.trim());
            } else if (type instanceof Double) {
                double number = Double.parseDouble(text);
                if (!Double.isFinite(number)) {
                    return Optional.empty();
                }
                parsed = number;
            } else if (type instanceof List<?>) {
                // Only string lists use a single text box. Capacity matrices have fixed tier slots.
                parsed = text.isBlank() ? List.of() : Arrays.stream(text.split(";", -1)).map(String::trim).toList();
            } else {
                parsed = text;
            }
        } catch (NumberFormatException invalid) {
            return Optional.empty();
        }
        return rule.test(parsed) ? Optional.of(parsed) : Optional.empty();
    }

    static Optional<List<Integer>> capacity(String group, List<String> fields, ForgeConfigSpec.ValueSpec rule) {
        try {
            List<Integer> values = fields.stream().map(String::trim).map(Integer::valueOf).toList();
            if (FactoryTierOrderingValidator.validateGroup(group, values).isEmpty() && rule.test(values)) {
                return Optional.of(values);
            }
        } catch (NumberFormatException invalid) {
            return Optional.empty();
        }
        return Optional.empty();
    }
}
