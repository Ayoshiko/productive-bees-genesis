package com.ayoshiko.productivebeesgenesis.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import net.minecraftforge.common.ForgeConfigSpec;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 配置树遍历工具：叶子路径、叶子值以及规格内的 {@link ForgeConfigSpec.ConfigValue} 收集。
 * <p>
 * 迁移服务与迁移资格判定都需要这些只读遍历，集中在此避免重复实现（SRP）。
 */
final class ConfigTraversal {

	private ConfigTraversal() {
	}

	/** NightConfig 3.6 的 copy 共享子表和列表，迁移计划不能改写用于判定玩家修改的原值。 */
	static CommentedConfig detachedCopy(CommentedConfig source) {
		CommentedConfig copy = CommentedConfig.copy(source);
		copy.valueMap().replaceAll((key, value) -> detachedValue(value));
		return copy;
	}

	static Object detachedValue(Object value) {
		if (value instanceof CommentedConfig child) return detachedCopy(child);
		if (value instanceof List<?> list) {
			List<Object> copy = new ArrayList<>(list.size());
			for (Object element : list) copy.add(detachedValue(element));
			return copy;
		}
		return value;
	}

	/** 收集配置中所有叶子键的点分路径，保持声明顺序。 */
	static Set<String> leafPaths(Config config) {
		Set<String> result = new LinkedHashSet<>();
		collectLeafPaths(config, new ArrayList<>(), result);
		return result;
	}

	/** 收集配置中所有叶子键及其值，用于按值比较两份配置。 */
	static Map<String, Object> leafValues(Config config) {
		Map<String, Object> result = new LinkedHashMap<>();
		collectLeafValues(config, new ArrayList<>(), result);
		return result;
	}

	/** 展平规格中的全部 ConfigValue（含嵌套段）。 */
	static List<ForgeConfigSpec.ConfigValue<?>> configValues(ForgeConfigSpec spec) {
		List<ForgeConfigSpec.ConfigValue<?>> result = new ArrayList<>();
		collectConfigValues(spec.getValues(), result);
		return result;
	}

	/** 读取配置中某个 ConfigValue 的原始值，缺失时回退到默认值。 */
	static Object readValue(ForgeConfigSpec.ConfigValue<?> value, Config config) {
		return config.getOrElse(value.getPath(), value::getDefault);
	}

	static String path(List<String> path) {
		return String.join(".", path);
	}

	/**
	 * 按归一化规则比较两个配置值。
	 * <p>
	 * TOML 解析与内存默认值会产生不同的数值包装类型（Integer/Long/Double）和枚举表示，
	 * 因此比较前统一归一化，避免把等价配置误判为被玩家修改过。
	 */
	static boolean sameValue(Object left, Object right) {
		return Objects.equals(normalizeValue(left), normalizeValue(right));
	}

	private static Object normalizeValue(Object value) {
		if (value instanceof Number number) {
			// 避免混合 Long/Double 的条件表达式把大于 2^53 的相邻整数判成相同。
			if (!Double.isFinite(number.doubleValue())) return number.doubleValue();
			return new BigDecimal(number.toString()).stripTrailingZeros();
		}
		if (value instanceof Enum<?> constant) return constant.name();
		if (value instanceof List<?> list) {
			List<Object> result = new ArrayList<>(list.size());
			for (Object element : list) result.add(normalizeValue(element));
			return result;
		}
		return value;
	}

	private static void collectLeafPaths(Config config, List<String> parent, Set<String> output) {
		for (Config.Entry entry : config.entrySet()) {
			List<String> path = new ArrayList<>(parent);
			path.add(entry.getKey());
			if (entry.getValue() instanceof Config child) collectLeafPaths(child, path, output);
			else output.add(path(path));
		}
	}

	private static void collectLeafValues(
			Config config, List<String> parent, Map<String, Object> output) {
		for (Config.Entry entry : config.entrySet()) {
			List<String> path = new ArrayList<>(parent);
			path.add(entry.getKey());
			if (entry.getValue() instanceof Config child) collectLeafValues(child, path, output);
			else output.put(path(path), entry.getValue());
		}
	}

	private static void collectConfigValues(
			UnmodifiableConfig config, List<ForgeConfigSpec.ConfigValue<?>> output) {
		for (UnmodifiableConfig.Entry entry : config.entrySet()) {
			Object value = entry.getValue();
			if (value instanceof ForgeConfigSpec.ConfigValue<?> configValue) output.add(configValue);
			else if (value instanceof UnmodifiableConfig child) collectConfigValues(child, output);
		}
	}
}
