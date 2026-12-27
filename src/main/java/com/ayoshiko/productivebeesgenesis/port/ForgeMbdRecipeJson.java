package com.ayoshiko.productivebeesgenesis.port;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.Map;

/** JSON boundary for the Multiblocked2 1.20.1 recipe serializer. */
final class ForgeMbdRecipeJson {
    private static final String SIZED = "mbd2:sized";
    private static final List<Map.Entry<String, String>> CHEMICAL_FIELDS = List.of(
            Map.entry("mek_gas", "gas"), Map.entry("mek_infuse", "infuse_type"),
            Map.entry("mek_pigment", "pigment"), Map.entry("mek_slurry", "slurry"));

    private ForgeMbdRecipeJson() {
    }

    static void convert(JsonObject recipe, boolean toNative) {
        for (String direction : List.of("inputs", "outputs")) {
            if (!(recipe.get(direction) instanceof JsonObject groups)) continue;
            for (JsonElement value : entries(groups, "item")) {
                JsonObject entry = value.getAsJsonObject();
                if (entry.get("content") instanceof JsonObject content) {
                    var converted = item(content, toNative);
                    if (!toNative && direction.equals("outputs")) restoreOutputEntity(converted);
                    entry.add("content", converted);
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
                    var matches = CHEMICAL_FIELDS.stream().filter(pair -> content.has(pair.getValue())).toList();
                    if (matches.size() != 1) throw new IllegalArgumentException("Expected one MBD2 chemical family");
                    var pair = matches.get(0);
                    content.add("type", content.remove(pair.getValue()));
                    append(groups, pair.getKey(), entry);
                }
                groups.remove("mek_chemical");
            } else {
                for (var pair : CHEMICAL_FIELDS) {
                    for (JsonElement value : entries(groups, pair.getKey())) {
                        JsonObject entry = value.getAsJsonObject();
                        JsonObject content = entry.getAsJsonObject("content");
                        content.add(pair.getValue(), content.remove("type"));
                        append(groups, "mek_chemical", entry);
                    }
                    groups.remove(pair.getKey());
                }
            }
        }
    }

    // MBD2 serializes both sides as ingredients. An egg output needs the complete EntityTag,
    // while an input comb still uses the portable bee_type matcher. Keep numeric NBT types via SNBT.
    private static void restoreOutputEntity(JsonObject material) {
        JsonElement item = material.has("items") ? material.get("items") : material.get("item");
        if (item == null || !item.isJsonPrimitive() || !"productivebees:spawn_egg_configurable_bee".equals(item.getAsString())) return;
        if (!(material.get("components") instanceof JsonObject components) || !components.has("productivebees:bee_type")) return;
        var nbt = ForgeItemStackCodec.components(components);
        components.remove("productivebees:bee_type");
        components.remove("minecraft:custom_data");
        components.addProperty("minecraft:entity_data", nbt.getCompound("EntityTag").toString());
        nbt.remove("EntityTag");
        if (!nbt.isEmpty()) components.addProperty("minecraft:custom_data", nbt.toString());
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
