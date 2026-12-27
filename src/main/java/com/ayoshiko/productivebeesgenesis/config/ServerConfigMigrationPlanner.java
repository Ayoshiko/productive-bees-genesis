package com.ayoshiko.productivebeesgenesis.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import net.minecraftforge.common.ForgeConfigSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 把旧的单文件服务端配置映射为三个领域配置的内容计划。
 * <p>
 * 只负责“值怎么搬”，不涉及磁盘事务与迁移资格判定（SRP）：
 * <ul>
 *   <li>标量/列表键按同名路径直接复制，非法值计入 invalid 并保留基线值；</li>
 *   <li>旧的每等级标量矩阵键按 {@link FactoryTierKey#groupIndex()} 填入新的分组数组；</li>
 *   <li>旧文件没有 balanceProfile 时补齐 pre-balance 时代的行为常量。</li>
 * </ul>
 */
final class ServerConfigMigrationPlanner {

	private static final Logger LOGGER = LoggerFactory.getLogger(
			"ProductiveBeesGenesis/ConfigMigrationPlanner");
	static final List<String> LEGACY_MATRIX_PREFIXES = List.of(
			"mek_centrifuge.stack_multiplier",
			"mek_centrifuge.input_stack_multiplier",
			"mek_centrifuge.fluid_tank_multiplier",
			"mek_apiary.stack_multiplier");

	/**
	 * 已停用的旧配置键：功能被移除或被更好的机制取代，迁移时视为「已识别但不再搬运」。
	 * <p>
	 * 与「未知键」区分开来：未知键说明我们漏了迁移映射（需要修代码），
	 * 停用键是有意为之（值留在备份文件里，不再写入新配置，也不产生告警噪音）。
	 * <ul>
	 *   <li>{@code mek_centrifuge.io_limit.maxExtractPerTick} — 外部拉取限流从未接线，
	 *       且与「让物流模组尽可能快地取走产物」的目标相反。</li>
	 *   <li>{@code mek_centrifuge.ejection.*} / {@code mek_apiary.ejection.*}
	 *       — Mekanism 弹出器时代的节流参数（弹出延迟、跳过刻数、最小间隔、长冷却、
	 *       单刻次数上限、最大速度模式…）。物品弹出改为自研全量通道后，这些参数要么
	 *       没有对应实现，要么只会拖慢吞吐；阻塞退避已内置为自适应常量，无需调参。</li>
	 *   <li>{@code mek_centrifuge.basic.fluidEjectRate} — 流体弹出固定为不限速，
	 *       实际速率由目标容器接收能力决定。</li>
	 *   <li>{@code advanced_beehive.simulateCooldown/saveInterval} — 对所有 PB 高级蜂箱生效的
	 *       扫描节流与存盘去抖已移除，避免改变未安装本模组升级的上游机器行为。</li>
	 * </ul>
	 */
	static final Set<String> RETIRED_LEGACY_PATHS = Set.of(
			"advanced_beehive.simulateCooldown",
			"advanced_beehive.saveInterval",
			"mek_centrifuge.io_limit.maxExtractPerTick",
			"mek_centrifuge.basic.fluidEjectRate",
			"mek_centrifuge.ejection.ejectDelay",
			"mek_centrifuge.ejection.ejectDelayActive",
			"mek_centrifuge.ejection.ejectSkipUnchanged",
			"mek_centrifuge.ejection.ejectSkipTicks",
			"mek_centrifuge.ejection.ejectMaxSpeedMode",
			"mek_centrifuge.ejection.ejectMinInterval",
			"mek_centrifuge.ejection.ejectBusyThreshold",
			"mek_centrifuge.ejection.ejectBusyCooldown",
			"mek_centrifuge.ejection.ejectMaxPerTick",
			"mek_centrifuge.ejection.ejectBlockedThreshold",
			"mek_centrifuge.ejection.ejectBlockedCooldown",
			"mek_apiary.ejection.ejectDelay",
			"mek_apiary.ejection.ejectDelayActive",
			"mek_apiary.ejection.ejectMaxSpeedMode",
			"mek_apiary.ejection.ejectMaxPerTick",
			"mek_apiary.ejection.ejectBlockedThreshold",
			"mek_apiary.ejection.ejectBlockedCooldown");

	private ServerConfigMigrationPlanner() {
	}

	/**
	 * 生成迁移计划。基线为每个目标的当前内容，因此新增的配置键会保留当前默认值。
	 *
	 * @param guard 逐键覆盖许可；玩家改过的键不会被旧文件覆盖
	 */
	static ServerConfigMigrationService.MigrationPlan createPlan(
			CommentedConfig legacy,
			List<ServerConfigMigrationService.MigrationTarget> targets,
			OverwriteGuard guard) throws IOException {
		List<ServerConfigMigrationService.PlannedTarget> plannedTargets =
				new ArrayList<>(targets.size());
		Set<String> recognizedLegacyPaths = new HashSet<>();
		Counters counters = new Counters();

		for (ServerConfigMigrationService.MigrationTarget target : targets) {
			CommentedConfig migrated = ConfigTraversal.detachedCopy(target.current());
			// Forge 47 连同注释一并校验。补齐模板缺失的规格和注释，原文件保持不变。
			target.spec().correct(migrated);
			for (ForgeConfigSpec.ConfigValue<?> value : ConfigTraversal.configValues(target.spec())) {
				String targetPath = ConfigTraversal.path(value.getPath());
				String matrixPrefix = matrixPrefix(targetPath);
				if (matrixPrefix != null) {
					copyLegacyMatrixGroup(legacy, migrated, value, matrixPrefix,
							recognizedLegacyPaths, guardFor(guard, target, targetPath), counters);
					continue;
				}
				if (!legacy.contains(targetPath)) continue;
				recognizedLegacyPaths.add(targetPath);
				if (!guardFor(guard, target, targetPath)) {
					counters.preserved++;
					continue;
				}
				ForgeConfigSpec.ValueSpec rule = target.spec().getSpec().get(value.getPath());
				Object raw = legacy.get(targetPath);
				if (rule.test(raw) && validNumber(value, raw)) {
					// Forge 允许字符串形式的布尔值，但 BooleanValue#get 需要真正的 Boolean。
					Object normalized = value instanceof ForgeConfigSpec.BooleanValue && raw instanceof String text
							? Boolean.valueOf(text) : ConfigTraversal.detachedValue(raw);
					migrated.set(value.getPath(), normalized);
					counters.copied++;
				} else {
					counters.invalid++;
				}
			}
			plannedTargets.add(new ServerConfigMigrationService.PlannedTarget(target, migrated));
		}

		if (!legacy.contains("balanceProfile")) {
			applyPreBalanceCompatibility(legacy, plannedTargets, guard);
		}
		for (ServerConfigMigrationService.PlannedTarget target : plannedTargets) {
			if (!target.target().spec().isCorrect(target.content())) {
				throw new IOException("迁移后的配置未通过规格校验: " + target.target().fileName());
			}
		}

		Set<String> unknownPaths = ConfigTraversal.leafPaths(legacy);
		unknownPaths.removeAll(recognizedLegacyPaths);
		unknownPaths.removeAll(RETIRED_LEGACY_PATHS);
		// 首次只迁移部分文件时，玩家保留的另一个领域依旧是已知配置。
		if (targets.size() < 3) unknownPaths.removeIf(ServerConfigMigrationPlanner::knownLegacyPath);
		if (!unknownPaths.isEmpty()) {
			LOGGER.warn("旧配置包含 {} 个未知键；这些键保留在备份中：{}",
					unknownPaths.size(), unknownPaths);
		}
		return new ServerConfigMigrationService.MigrationPlan(
				List.copyOf(plannedTargets), counters.copied, counters.invalid,
				counters.preserved, Set.copyOf(unknownPaths));
	}

	private static boolean knownLegacyPath(String path) {
		if (ModConfig.GAMEPLAY_SERVER_SPEC.getSpec().get(path) instanceof ForgeConfigSpec.ValueSpec
				|| ModConfig.MACHINES_SERVER_SPEC.getSpec().get(path) instanceof ForgeConfigSpec.ValueSpec
				|| ModConfig.CAPACITIES_SERVER_SPEC.getSpec().get(path) instanceof ForgeConfigSpec.ValueSpec) {
			return true;
		}
		String prefix = matrixPrefix(path);
		if (prefix == null) return false;
		String key = path.substring(prefix.length() + 1);
		for (FactoryTierKey tier : FactoryTierKey.values()) {
			if (tier.configKey().equals(key)) return true;
		}
		return false;
	}

	private static boolean guardFor(
			OverwriteGuard guard,
			ServerConfigMigrationService.MigrationTarget target,
			String path) {
		return guard.allowsOverwrite(target.fileName(), path);
	}

	private static void copyLegacyMatrixGroup(
			CommentedConfig legacy,
			CommentedConfig migrated,
			ForgeConfigSpec.ConfigValue<?> targetValue,
			String matrixPrefix,
			Set<String> recognizedPaths,
			boolean allowOverwrite,
			Counters counters) {
		String group = targetValue.getPath().get(targetValue.getPath().size() - 1);
		List<FactoryTierKey> tiers = FactoryTierKey.groupTiers(group);
		String groupPath = ConfigTraversal.path(targetValue.getPath());
		boolean present = legacy.contains(groupPath);
		boolean grouped = false;
		List<Integer> migratedValues = integerGroup(ConfigTraversal.readValue(targetValue, migrated), tiers.size());
		if (migratedValues == null) throw new IllegalStateException("容量矩阵基线非法: " + groupPath);
		int copied = 0;
		int invalid = 0;
		if (present) {
			recognizedPaths.add(groupPath);
			List<Integer> values = integerGroup(legacy.get(groupPath), tiers.size());
			if (values == null) {
				invalid++;
			} else {
				// 同时存在旧等级键时，完整的新分组数组优先。
				migratedValues = values;
				grouped = true;
				copied++;
			}
		}
		for (FactoryTierKey tier : tiers) {
			String legacyPath = matrixPrefix + "." + tier.configKey();
			if (!legacy.contains(legacyPath)) continue;
			recognizedPaths.add(legacyPath);
			if (grouped) continue;
			present = true;
			Object raw = legacy.get(legacyPath);
			Integer value = positiveInteger(raw);
			if (value == null) {
				invalid++;
				continue;
			}
			migratedValues.set(tier.groupIndex(), value);
			copied++;
		}
		if (!allowOverwrite) {
			// 玩家改过这一组容量数组：整组保留当前值，避免出现半旧半新的容量阶梯。
			if (present) counters.preserved++;
			return;
		}
		counters.copied += copied;
		counters.invalid += invalid;
		if (copied > 0) migrated.set(targetValue.getPath(), migratedValues);
	}

	/**
	 * 旧文件没有 balanceProfile 时（1.0.4 之前），把平衡开关固定为当时的实际行为，
	 * 并按旧上限范围还原玩家调过的升级数量，避免更新后被新默认值悄悄改动数值。
	 */
	private static void applyPreBalanceCompatibility(
			CommentedConfig legacy,
			List<ServerConfigMigrationService.PlannedTarget> targets,
			OverwriteGuard guard) {
		CommentedConfig gameplay = contentOrNull(targets, ModConfig.GAMEPLAY_SERVER_FILE_NAME);
		if (gameplay != null) {
			setGuarded(guard, ModConfig.GAMEPLAY_SERVER_FILE_NAME, gameplay,
					"balanceProfile", BalancePreset.CUSTOM.name());
			setGuarded(guard, ModConfig.GAMEPLAY_SERVER_FILE_NAME, gameplay,
					"balance.productivityUpgradeTiersExclusive",
					BalanceConfig.LEGACY_PRODUCTIVITY_EXCLUSIVE);
			setGuarded(guard, ModConfig.GAMEPLAY_SERVER_FILE_NAME, gameplay,
					"balance.speedUpgradeTiersExclusive", BalanceConfig.LEGACY_SPEED_EXCLUSIVE);
			setGuarded(guard, ModConfig.GAMEPLAY_SERVER_FILE_NAME, gameplay,
					"balance.centrifugeProductivityAffectsOutput",
					BalanceConfig.LEGACY_CENTRIFUGE_OUTPUT);
			setGuarded(guard, ModConfig.GAMEPLAY_SERVER_FILE_NAME, gameplay,
					"balance.apiaryBeeGenesAffectWork",
					BalanceConfig.LEGACY_APIARY_BEE_GENES_AFFECT_WORK);
		}
		CommentedConfig machines = contentOrNull(targets, ModConfig.MACHINES_SERVER_FILE_NAME);
		if (machines == null) return;
		for (String path : List.of(
				"mek_apiary.pb_upgrade.productivityMaxCount",
				"mek_apiary.pb_upgrade.timeMaxCount",
				"mek_centrifuge.pb_upgrade.productivityMaxCount",
				"mek_centrifuge.pb_upgrade.timeMaxCount")) {
			setGuarded(guard, ModConfig.MACHINES_SERVER_FILE_NAME, machines, path,
					legacyInt(legacy, path, BalanceConfig.LEGACY_PB_UPGRADE_LIMIT, 1, 64));
		}
		setGuarded(guard, ModConfig.MACHINES_SERVER_FILE_NAME, machines,
				"mek_centrifuge.me_upgrade.maxStackUpgrades",
				legacyInt(legacy, "mek_centrifuge.me_upgrade.maxStackUpgrades",
						BalanceConfig.LEGACY_STACK_UPGRADE_LIMIT, 8, 32));
	}

	private static void setGuarded(
			OverwriteGuard guard,
			String fileName,
			CommentedConfig content,
			String path,
			Object value) {
		if (!guard.allowsOverwrite(fileName, path)) return;
		content.set(path, value);
	}

	private static CommentedConfig contentOrNull(
			List<ServerConfigMigrationService.PlannedTarget> targets, String fileName) {
		return targets.stream()
				.filter(target -> target.target().fileName().equals(fileName))
				.findFirst()
				.map(ServerConfigMigrationService.PlannedTarget::content)
				.orElse(null);
	}

	private static int legacyInt(
			CommentedConfig legacy, String path, int fallback, int minimum, int maximum) {
		Integer value = positiveInteger(legacy.get(path));
		return value != null && value >= minimum && value <= maximum ? value : fallback;
	}

	static String matrixPrefix(String targetPath) {
		for (String prefix : LEGACY_MATRIX_PREFIXES) {
			if (targetPath.startsWith(prefix + ".")) return prefix;
		}
		return null;
	}

	private static List<Integer> integerGroup(Object raw, int expectedSize) {
		if (!(raw instanceof List<?> values) || values.size() != expectedSize) return null;
		List<Integer> result = new ArrayList<>(expectedSize);
		for (Object value : values) {
			Integer integer = positiveInteger(value);
			if (integer == null) return null;
			result.add(integer);
		}
		return result;
	}

	private static Integer positiveInteger(Object value) {
		if (!(value instanceof Number number)) return null;
		long candidate = number.longValue();
		if (candidate < 1 || candidate > Integer.MAX_VALUE
				|| number.doubleValue() != candidate) {
			return null;
		}
		return (int) candidate;
	}

	private static boolean validNumber(ForgeConfigSpec.ConfigValue<?> setting, Object raw) {
		// Range.test 以 double 比较且不检查整数，避免把小数静默截断或饱和到 Long.MAX_VALUE。
		if (!(setting instanceof ForgeConfigSpec.IntValue || setting instanceof ForgeConfigSpec.LongValue)) {
			return true;
		}
		return raw instanceof Number number && ConfigTraversal.sameValue(number, number.longValue());
	}

	private static final class Counters {
		private int copied;
		private int invalid;
		private int preserved;
	}

	/** 逐键覆盖许可：返回 false 表示该键由玩家维护，旧文件的值不得覆盖。 */
	@FunctionalInterface
	interface OverwriteGuard {
		OverwriteGuard ALLOW_ALL = (fileName, path) -> true;

		boolean allowsOverwrite(String fileName, String path);
	}
}
