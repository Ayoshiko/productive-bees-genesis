package com.ayoshiko.productivebeesgenesis.compat.kubejs;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.latvian.mods.kubejs.event.EventJS;
import dev.latvian.mods.rhino.util.HideFromJS;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Map;

/**
	 * 蜜蜂配方注册事件
	 * <br/>
	 * 在 KubeJS 6 服务端数据包准备阶段触发，允许整合包作者通过脚本
	 * 动态添加 ProductiveBees 的蜜蜂相关配方：
	 * <ul>
	 *   <li>繁殖配方（bee_breeding）— 两只亲代蜜蜂繁殖出子代</li>
	 *   <li>钓鱼配方（bee_fishing）— 在特定群系钓鱼获得蜜蜂</li>
	 *   <li>转化配方（bee_conversion）— 用物品将源蜜蜂转化为目标蜜蜂</li>
	 *   <li>生成配方（bee_spawning）— 在特定群系的蜂巢中生成蜜蜂</li>
	 *   <li>离心机配方（centrifuge）— 离心蜜脾获得产物</li>
	 *   <li>蜂箱产出配方（advanced_beehive）— 蜜蜂在蜂箱中产出蜜脾</li>
	 *   <li>mek_data 合成配方（mekanism:mek_data）— Mekanism 数据合成</li>
	 * </ul>
	 * <p>
	 * 显式群系列表先生成原生标签，配方在当前代际的 Forge 条件与标签可用后解析。
	 * <p>
	 * 用法示例（server_scripts）：
	 * <pre>{@code
	 * // 万象获取与蜂箱产出参数仍由服务器 TOML 覆盖；钓鱼/生成默认关闭。编辑器受管 custom 条目除外。
	 * // Server TOML overrides Myriad acquisition and beehive outputs; fishing/spawning default to disabled.
	 * // Bee Designer's managed custom entries retain their own parameters; the Myriad master switch still applies.
	 * MyriadBeeEvents.register(event => {
	 *     // 繁殖配方
	 *     event.addBreeding('mymod:custom_breeding', 'productivebees:iron', 'productivebees:gold',
	 * 'productivebees:myriadcreations')
	 *
	 *     // 钓鱼配方（群系列表或标签）
	 *     event.addFishing('mymod:custom_fishing', 'productivebees:myriadcreations', ['minecraft:ocean'], 0.15)
	 *
	 *     // 转化配方
	 *     event.addConversion('mymod:custom_conversion', 'minecraft:bee',
	 * 'productivebees:myriadcreations', 'minecraft:stick', 1.0)
	 *
	 *     // 生成配方
	 *     event.addSpawning('mymod:custom_spawning', 'productivebees:stone_nest',
	 * 'productivebees:myriadcreations', '#forge:is_plains')
	 *
	 *     // 离心机配方（使用默认流体和 processingTime）
	 *     event.addCentrifuge('mymod:custom_centrifuge', 'productivebees:myriadcreations',
	 * ['productivebees:wax|1.0', '#productivebees:configurable_honeycombs|1.0'])
	 *
	 *     // 离心机配方（自定义流体和 processingTime）
	 *     event.addCentrifuge('mymod:custom_centrifuge2', 'productivebees:myriadcreations',
	 * ['productivebees:wax|0.5'], 500, 'minecraft:water', 100)
	 *
	 *     // 蜂箱产出配方
	 *     event.addBeeProduce('mymod:custom_produce', 'productivebees:myriadcreations',
	 * ['productivebees:configurable_honeycomb|1.0'])
	 *
	 *     // mek_data 合成配方
	 *     event.addMekData('mymod:custom_mek_data', ['AB'], {A: 'minecraft:iron_ingot', B:
	 * 'minecraft:gold_ingot'}, 'minecraft:gold_nugget')
	 * })
	 * }</pre>
	 */
public class MyriadBeeRegisterEventJS extends EventJS {

	private final Map<ResourceLocation, JsonElement> recipeJsons;
	private final java.util.Set<ResourceLocation> removed;

	/**
	 * @param recipeJsons 当前重载的待添加配方
	 */
	public MyriadBeeRegisterEventJS(Map<ResourceLocation, JsonElement> recipeJsons) {
		this(recipeJsons, new java.util.HashSet<>());
	}

	public MyriadBeeRegisterEventJS(Map<ResourceLocation, JsonElement> recipeJsons,
			java.util.Set<ResourceLocation> removed) {
		this.recipeJsons = recipeJsons;
		this.removed = removed;
	}

	// ==================== 繁殖配方 ====================

	/**
	 * 添加蜜蜂繁殖配方（默认死亡概率 0）
	 *
	 * @param id       配方 ID（如 "mymod:custom_breeding"）
	 * @param parent1  亲代 1 蜜蜂类型（如 "productivebees:iron"）
	 * @param parent2  亲代 2 蜜蜂类型
	 * @param offspring 子代蜜蜂类型
	 */
	public void addBreeding(String id, String parent1, String parent2, String offspring) {
		addBreeding(id, parent1, parent2, offspring, 0.0f);
	}

	/**
	 * 保留旧脚本的带死亡概率重载
	 *
	 * @param deathChance PB12 没有亲代死亡字段，仅接受 0
	 */
	public void addBreeding(String id, String parent1, String parent2, String offspring, float deathChance) {
		requireNonEmpty(parent1, "parent1");
		requireNonEmpty(parent2, "parent2");
		requireNonEmpty(offspring, "offspring");
		if (deathChance != 0) throw new IllegalArgumentException("Productive Bees 12 does not support parentDeathChance");
		JsonObject json = new JsonObject();
		json.addProperty("type", "productivebees:bee_breeding");
		json.addProperty("parent1", parent1);
		json.addProperty("parent2", parent2);
		JsonArray children = new JsonArray();
		children.add(offspring);
		json.add("offspring", children);
		putRecipe(id, json);
	}

	// ==================== 钓鱼配方 ====================

	/**
	 * 添加蜜蜂钓鱼配方
	 *
	 * @param id     配方 ID
	 * @param bee    钓鱼获得的蜜蜂类型
	 * @param biomes 群系规格，支持 String（标签 "#xxx" 或单个群系 "minecraft:ocean"）或 List&lt;String&gt;（群系列表）
	 * @param chance 钓鱼成功率（0~1）
	 */
	public void addFishing(String id, String bee, Object biomes, float chance) {
		requireNonEmpty(bee, "bee");
		JsonObject json = new JsonObject();
		json.addProperty("type", "productivebees:bee_fishing");
		json.addProperty("bee", bee);
		json.add("biomes", MyriadBeeJsonSerializer.biomeNames(biomes));
		MyriadBeeJsonSerializer.validateProbability(chance);
		json.addProperty("chance", chance);
		putRecipe(id, json);
	}

	// ==================== 转化配方 ====================

	/**
	 * 添加蜜蜂转化配方
	 *
	 * @param id      配方 ID
	 * @param source  源蜜蜂类型（被转化的蜜蜂）
	 * @param result  目标蜜蜂类型（转化后的蜜蜂）
	 * @param item    转化所需物品 ID（如 "minecraft:stick"）
	 * @param chance  转化成功率（0~1）
	 */
	public void addConversion(String id, String source, String result, String item, float chance) {
		requireNonEmpty(source, "source");
		requireNonEmpty(result, "result");
		requireNonEmpty(item, "item");
		JsonObject json = new JsonObject();
		json.addProperty("type", "productivebees:bee_conversion");
		json.addProperty("source", source);
		json.addProperty("result", result);
		json.addProperty("chance", MyriadBeeJsonSerializer.percentage(chance));
		JsonObject itemJson = new JsonObject();
		itemJson.addProperty("item", item);
		json.add("item", itemJson);
		putRecipe(id, json);
	}

	// ==================== 生成配方 ====================

	/** Rhino 2001 会将字符串同时视作 String 和 List 的候选，脚本端只暴露一个明确的入口。 */
	public void addSpawning(String id, String nest, Object output, Object biomes) {
		if (output instanceof CharSequence text) {
			addSpawning(id, nest, text.toString(), biomes);
		} else if (output instanceof List<?> list) {
			var bees = new java.util.ArrayList<String>(list.size());
			for (Object value : list) {
				if (!(value instanceof CharSequence text)) throw new IllegalArgumentException("Expected a bee ID: " + value);
				bees.add(text.toString());
			}
			addSpawning(id, nest, bees, biomes);
		} else {
			throw new IllegalArgumentException("Expected a bee ID or a list of bee IDs");
		}
	}

	/**
	 * 添加蜜蜂生成配方（单个产物蜜蜂）
	 *
	 * @param id       配方 ID
	 * @param nest     蜂巢物品 ID（如 "productivebees:stone_nest"）
	 * @param output   生成的蜜蜂类型
	 * @param biomes   群系规格，支持 String（标签或单个群系）或 List&lt;String&gt;
	 */
	@HideFromJS
	public void addSpawning(String id, String nest, String output, Object biomes) {
		requireNonEmpty(output, "output");
		addSpawning(id, nest, List.of(output), biomes);
	}

	/**
	 * 添加蜜蜂生成配方（多个产物蜜蜂）
	 *
	 * @param outputs  生成的蜜蜂类型列表
	 */
	@HideFromJS
	public void addSpawning(String id, String nest, List<String> outputs, Object biomes) {
		requireNonEmpty(nest, "nest");
		if (outputs.isEmpty()) throw new IllegalArgumentException("Expected at least one spawning result");
		JsonObject json = new JsonObject();
		json.addProperty("type", "productivebees:bee_spawning");
		JsonObject ingredient = new JsonObject();
		ingredient.addProperty("item", nest);
		json.add("ingredient", ingredient);
		JsonArray results = new JsonArray();
		for (String output : outputs) {
			requireNonEmpty(output, "output");
			var bee = new JsonObject();
			bee.addProperty("bee", output);
			results.add(bee);
		}
		json.add("results", results);
		if (!"any".equals(biomes)) {
			var names = MyriadBeeJsonSerializer.biomeNames(biomes);
			if (names.size() == 1 && names.get(0).getAsString().startsWith("#")) {
				json.add("biomes", names.get(0));
			} else if (!names.isEmpty()) {
				json.add("biomes", names);
			}
		}
		putRecipe(id, json);
	}

	// ==================== 离心机配方 ====================

	/**
	 * 添加离心机配方（使用默认流体 250mb 蜂蜜、处理时间 200 tick）
	 *
	 * @param id      配方 ID（如 "mymod:custom_centrifuge"）
	 * @param input   蜜蜂类型 ID（如 "productivebees:myriadcreations"）
	 * @param outputs 产出列表，每个格式 "item|chance" 或 "#tag|chance"，chance 可省略默认 1.0
	 */
	public void addCentrifuge(String id, String input, List<String> outputs) {
		addCentrifuge(id, input, outputs, 250, "productivebees:honey", 200);
	}

	/**
	 * 添加离心机配方（自定义流体和处理时间）
	 *
	 * @param id             配方 ID
	 * @param input          蜜蜂类型 ID
	 * @param outputs        产出列表，每个格式 "item|chance" 或 "#tag|chance"
	 * @param fluidAmount    流体数量（mb）
	 * @param fluidType      流体类型 ID（如 "productivebees:honey"）
	 * @param processingTime 处理时间（tick）
	 */
	public void addCentrifuge(String id, String input, List<String> outputs,
			int fluidAmount, String fluidType, int processingTime) {
		requireNonEmpty(input, "input");
		requireNonEmpty(fluidType, "fluidType");
		JsonObject json = new JsonObject();
		json.addProperty("type", "productivebees:centrifuge");

		// Forge 1.20.1 使用严格 NBT 匹配蜜脾上的 EntityTag.type。
		json.add("ingredient", MyriadBeeJsonSerializer.beeTypeIngredient("productivebees:configurable_honeycomb", input));

		// outputs 数组，每个产出根据 # 前缀决定 tag 或 item
		JsonArray outputsArr = new JsonArray();
		for (String output : outputs) {
			outputsArr.add(MyriadBeeJsonSerializer.parseChancedOutput(output));
		}
		json.add("outputs", outputsArr);

		// 流体产出
		JsonObject fluid = new JsonObject();
		fluid.addProperty("fluid", fluidType);
		if (fluidAmount > 0) {
			JsonObject fluidResult = new JsonObject();
			fluidResult.add("fluid", fluid);
			fluidResult.addProperty("amount", fluidAmount);
			outputsArr.add(fluidResult);
		}

		json.addProperty("processingTime", processingTime);
		putRecipe(id, json);
	}

	// ==================== 蜂箱产出配方 ====================

	/**
	 * 添加蜂箱产出配方
	 *
	 * @param id      配方 ID
	 * @param beeType 蜜蜂类型 ID（如 "productivebees:myriadcreations"）
	 * @param results 产出列表，每个格式 "item|chance"，chance 可省略默认 1.0。
	 *                PB 可配置蜜脾自动附加 EntityTag.type
	 */
	public void addBeeProduce(String id, String beeType, List<String> results) {
		requireNonEmpty(beeType, "beeType");
		JsonObject json = new JsonObject();
		json.addProperty("type", "productivebees:advanced_beehive");
		// 蜂箱产出配方的 ingredient 是蜜蜂类型字符串
		json.addProperty("ingredient", beeType);

		JsonArray resultsArr = new JsonArray();
		for (String result : results) {
			resultsArr.add(MyriadBeeJsonSerializer.parseBeeProduceResult(result, beeType));
		}
		json.add("results", resultsArr);
		putRecipe(id, json);
	}

	// ==================== mek_data 合成配方 ====================

	/**
	 * 添加 Mekanism mek_data 合成配方
	 * <br/>
	 * mek_data 本质是 shaped 合成的包装，字段结构与原版 shaped 完全相同。
	 *
	 * @param id     配方 ID
	 * @param pattern 合成图案（如 ["ABC", "DEF", "GHI"]）
	 * @param key    字符到物品映射（如 {"A": "minecraft:iron_ingot"}），
	 *               值支持 "item:xxx" 或 "#tag:xxx" 形式，默认按 item 解析
	 * @param result 结果物品 ID
	 */
	public void addMekData(String id, List<String> pattern, Map<String, String> key, String result) {
		requireNonEmpty(result, "result");
		JsonObject json = new JsonObject();
		json.addProperty("type", "mekanism:mek_data");
		json.addProperty("category", "equipment");

		// pattern 数组
		JsonArray patternArr = new JsonArray();
		for (String row : pattern) {
			patternArr.add(row);
		}
		json.add("pattern", patternArr);

		// key 映射，值支持 #tag 前缀
		JsonObject keyObj = new JsonObject();
		for (Map.Entry<String, String> entry : key.entrySet()) {
			JsonObject ingredient = new JsonObject();
			String val = entry.getValue();
			if (val.startsWith("#")) {
				ingredient.addProperty("tag", MyriadBeeJsonSerializer.tagId(val));
			} else {
				ingredient.addProperty("item", val);
			}
			keyObj.add(entry.getKey(), ingredient);
		}
		json.add("key", keyObj);

		// result 对象
		JsonObject resultObj = new JsonObject();
		resultObj.addProperty("count", 1);
		resultObj.addProperty("item", result);
		json.add("result", resultObj);

		putRecipe(id, json);
	}

	// ==================== 移除配方 ====================

	/**
	 * 按配方 ID 移除配方
	 *
	 * @param id 配方 ID（如 "productivebees:myriadcreations"）
	 */
	public void remove(String id) {
		if (id == null || id.isBlank()) {
			throw new IllegalArgumentException("配方 ID 不能为空");
		}
		ResourceLocation key = ResourceLocation.parse(id);
		recipeJsons.remove(key);
		removed.add(key);
	}

	// ==================== 内部工具方法 ====================

	/**
	 * 将配方 JSON 放入配方映射
	 */
	private void putRecipe(String id, JsonObject json) {
		// 所有配方都要求有效 ID
		if (id == null || id.isBlank()) {
			throw new IllegalArgumentException("配方 ID 不能为空");
		}
		ResourceLocation key = ResourceLocation.parse(id);
		removed.remove(key);
		recipeJsons.put(key, json);
	}

	/**
	 * 拒绝空参数
	 */
	private static void requireNonEmpty(String value, String paramName) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(paramName + " 不能为空");
		}
	}
}
