package com.ayoshiko.productivebeesgenesis.port;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.Map;

/** JSON boundary for the Multiblocked2 1.20.1 recipe serializer. */
final class ForgeMbdRecipeJson {
    private static final String SIZED = "mbd2:sized";
    private static final Map<String, String> CHEMICAL_FIELDS = Map.of(
            "mek_gas", "gas", "mek_infuse", "infuse_type", "mek_pigment", "pigment", "mek_slurry", "slurry");

    private ForgeMbdRecipeJson() {
    }

    static void convert(JsonObject recipe, boolean toNative) {
        for (String direction : List.of("inputs", "outputs")) {
            if (!(recipe.get(direction) instanceof JsonObject groups)) continue;
            for (JsonElement value : entries(groups, "item")) {
                JsonObject entry = value.getAsJsonObject();
                if (entry.get("content") instanceof JsonObject content) {
                    entry.add("content", item(content, toNative));
                }
            }
            for (JsonElement value : entries(groups, "fluid")) {
                JsonObject entry = value.getAsJsonObject();
                if (entry.get("content") instanceof JsonObject content) {
                    fluid(content, toNative);
                }
            }
            if (toNative) {
                for (JsonElement value : entries(groups, "mek_chemical")) {
                    JsonObject entry = value.getAsJsonObject();
                    JsonObject content = entry.getAsJsonObject("content");
                    String capability = CHEMICAL_FIELDS.entrySet().stream()
                            .filter(pair -> content.has(pair.getValue())).map(Map.Entry::getKey).findFirst()
                            .orElseThrow(() -> new IllegalArgumentException("Unsupported MBD2 chemical"));
                    content.add("type", content.remove(CHEMICAL_FIELDS.get(capability)));
                    append(groups, capability, entry);
                }
                groups.remove("mek_chemical");
            } else {
                for (String capability : CHEMICAL_FIELDS.keySet()) {
                    for (JsonElement value : entries(groups, capability)) {
                        JsonObject entry = value.getAsJsonObject();
                        JsonObject content = entry.getAsJsonObject("content");
                        content.add(CHEMICAL_FIELDS.get(capability), content.remove("type"));
                        append(groups, "mek_chemical", entry);
                    }
                    groups.remove(capability);
                }
            }
        }
    }

    private static JsonObject item(JsonObject content, boolean toNative) {
        if (toNative && !(content.has("type") && SIZED.equals(content.get("type").getAsString()))) {
            JsonObject sized = new JsonObject();
            sized.addProperty("type", SIZED);
            JsonElement count = content.remove("count");
            if (count == null) sized.addProperty("count", 1); else sized.add("count", count);
            sized.add("ingredient", content);
            return sized;
        }
        if (!toNative && content.has("type") && SIZED.equals(content.get("type").getAsString())
                && content.get("ingredient") instanceof JsonObject ingredient) {
            ingredient.add("count", content.get("count"));
            return ingredient;
        }
        return content;
    }

    private static void fluid(JsonObject content, boolean toNative) {
        if (toNative && !content.has("value")) {
            JsonObject value = new JsonObject();
            for (String field : List.of("fluid", "tag")) {
                if (content.has(field)) value.add(field, content.remove(field));
            }
            content.add("value", value);
        } else if (!toNative && content.has("value")) {
            JsonElement value = content.get("value");
            if (value instanceof JsonArray array && array.size() == 1) value = array.get(0);
            if (value instanceof JsonObject single) {
                content.remove("value");
                single.entrySet().forEach(entry -> content.add(entry.getKey(), entry.getValue()));
            }
        }
    }

    private static JsonArray entries(JsonObject groups, String key) {
        return groups.has(key) ? groups.getAsJsonArray(key) : new JsonArray();
    }

    private static void append(JsonObject groups, String key, JsonObject entry) {
        JsonArray values = entries(groups, key);
        values.add(entry);
        groups.add(key, values);
    }
}
