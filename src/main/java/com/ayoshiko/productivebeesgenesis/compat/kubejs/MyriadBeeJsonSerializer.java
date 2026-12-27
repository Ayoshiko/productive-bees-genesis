package com.ayoshiko.productivebeesgenesis.compat.kubejs;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.resources.ResourceLocation;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Function;

/** KubeJS 6 脚本与 Productive Bees 12 的配方 JSON 转换。 */
public final class MyriadBeeJsonSerializer {

	private MyriadBeeJsonSerializer() {
	}

	public static JsonObject beeTypeIngredient(String itemId, String beeType) {
		JsonObject item = new JsonObject();
		item.addProperty("type", "forge:nbt");
		item.addProperty("item", itemId);
		JsonObject entity = new JsonObject();
		entity.addProperty("type", beeType);
		JsonObject nbt = new JsonObject();
		nbt.add("EntityTag", entity);
		item.add("nbt", nbt);
		return item;
	}

	static void validateProbability(double probability) {
		if (!Double.isFinite(probability) || probability < 0 || probability > 1) {
			throw new IllegalArgumentException("Probability must be a finite value in [0, 1]");
		}
	}

	static int percentage(double probability) {
		validateProbability(probability);
		return (int) Math.round(probability * 100);
	}

	static JsonArray biomeNames(Object biomes) {
		if (biomes == null) throw new IllegalArgumentException("Expected a biome ID, tag or list");
		var values = biomes instanceof List<?> list ? list : List.of(biomes);
		var names = new LinkedHashSet<String>();
		for (Object value : values) names.add(biomeName(value));
		JsonArray result = new JsonArray();
		names.forEach(result::add);
		return result;
	}

	/** PB12 比较的是完整群系 ID。标签从本轮 Forge 重载读取，不使用上一次发布的注册表。 */
	static JsonArray fishingBiomes(JsonArray biomes, Function<ResourceLocation, List<String>> tagMembers) {
		var names = new LinkedHashSet<String>();
		for (JsonElement value : biomes) {
			String text = value.getAsString();
			if (text.startsWith("#")) {
				var members = tagMembers.apply(ResourceLocation.parse(text.substring(1)));
				if (members.isEmpty()) throw new IllegalArgumentException("Empty or missing fishing biome tag " + text);
				names.addAll(members);
			} else {
				names.add(text);
			}
		}
		JsonArray result = new JsonArray();
		names.forEach(result::add);
		return result;
	}

	static String biomeName(Object value) {
		if (!(value instanceof CharSequence sequence) || sequence.toString().isBlank()) {
			throw new IllegalArgumentException("Expected a biome ID or tag: " + value);
		}
		String text = sequence.toString();
		if (!text.startsWith("#")) return ResourceLocation.parse(text).toString();
		return "#" + tagId(text);
	}

	static String tagId(String text) {
		if (text.length() == 1) throw new IllegalArgumentException("Empty tag");
		String id = text.startsWith("#c:") ? "forge:" + text.substring(3) : text.substring(1);
		return ResourceLocation.parse(id).toString();
	}

	/**
	 * 将群系规格转换为 JSON 元素
	 * <br/>
	 * 支持以下输入：
	 * <ul>
	 *   <li>String — 标签（"#minecraft:is_ocean"）或单个群系 ID（"minecraft:ocean"）</li>
	 *   <li>List&lt;?&gt; — 群系 ID 列表，转为 JSON 数组</li>
	 * </ul>
	 * 保留此通用转换供已有调用者使用。注册事件另按 PB12 各种配方的不同格式转换。
	 *
	 * @param biomes 群系规格，支持 String 或 List&lt;?&gt;
	 * @return 转换后的 JSON 元素（JsonPrimitive 或 JsonArray）
	 */
	public static JsonElement toJsonElement(Object biomes) {
		if (biomes instanceof String s) {
			return new JsonPrimitive(s);
		}
		if (biomes instanceof List<?> list) {
			JsonArray arr = new JsonArray();
			for (Object o : list) {
				arr.add(String.valueOf(o));
			}
			return arr;
		}
		// 兜底：转为字符串
		return new JsonPrimitive(String.valueOf(biomes));
	}

	/** 离心机物品产出，支持 item|chance 和 #tag|chance。 */
	public static JsonObject parseChancedOutput(String output) {
		return itemOutput(output, null);
	}

	/** 蜂箱产出。仅 PB 可配置蜜脾使用 EntityTag.type 区分不同蜂种。 */
	public static JsonObject parseBeeProduceResult(String result, String beeType) {
		return itemOutput(result, beeType);
	}

	private static JsonObject itemOutput(String output, String beeType) {
		String[] parts = output.split("\\|", -1);
		String itemId = parts[0].trim();
		if (itemId.isEmpty() || parts.length > 2) throw new IllegalArgumentException("Expected item|chance: " + output);
		double chance = 1.0;
		if (parts.length == 2 && !parts[1].isBlank()) {
			try {
				chance = Double.parseDouble(parts[1].trim());
			} catch (NumberFormatException e) {
				// 保留已有脚本对非数字文本的警告和默认值。数值越界仍明确拒绝。
				ProductiveBeesGenesis.LOGGER.warn("无效的概率值 {}，使用默认值 1.0", parts[1]);
			}
		}

		JsonObject resultJson = new JsonObject();
		JsonObject itemJson = new JsonObject();
		if (itemId.startsWith("#")) {
			itemJson.addProperty("tag", tagId(itemId));
		} else if (beeType != null && itemId.equals("productivebees:configurable_honeycomb")) {
			itemJson = beeTypeIngredient(itemId, beeType);
		} else {
			itemJson.addProperty("item", itemId);
		}
		resultJson.add("item", itemJson);
		// PB12 对离心和蜂箱物品采用 nextInt(100) <= chance，0% 的原生阈值为 -1。
		resultJson.addProperty("chance", percentage(chance) - 1);
		return resultJson;
	}
}
