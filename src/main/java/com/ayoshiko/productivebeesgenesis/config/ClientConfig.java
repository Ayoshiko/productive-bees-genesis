package com.ayoshiko.productivebeesgenesis.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.core.file.FileConfig;
import net.minecraftforge.common.ForgeConfigSpec;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Map;
import java.util.Objects;

/**
	 * 客户端配置 — 仅影响本地渲染/显示
	 * <p>
	 * 从 {@link ModConfig} 抽取的独立配置类（Task 21），遵循单一职责原则（SRP）。
	 * 实例由 {@link ModConfig#CLIENT} 聚合持有，外部访问路径 {@code ModConfig.CLIENT.xxx} 保持不变。
	 */
public final class ClientConfig {
	private CommentedConfig loaded;

	// ========== 彩虹特效（纯客户端渲染）==========
	public final ForgeConfigSpec.BooleanValue rainbowMode;
	public final ForgeConfigSpec.BooleanValue particleEffectEnabled;
	public final ForgeConfigSpec.BooleanValue glowEnabled;
	public final ForgeConfigSpec.IntValue particleCount;

	// ========== MEK离心机端口可视化（纯客户端渲染）==========
	public final ForgeConfigSpec.BooleanValue showPortColors;
	public final ForgeConfigSpec.IntValue portColorRenderRange;

	// ========== 窗口位置持久化（独立于 MEK 配置系统）==========
	public final WindowPositionConfigSection windowPositions = new WindowPositionConfigSection();

	ClientConfig(ForgeConfigSpec.Builder builder) {
		// 彩虹特效配置（仅客户端可见的粒子/光晕开关）
		builder.push("rainbow_effects").comment("万象创世蜜蜂彩虹特效配置（仅客户端生效）");

		rainbowMode = builder
				.comment("启用彩虹模式（颜色会动态变化）")
				.translation("productivebeesgenesis.configuration.rainbow_effects.rainbowMode")
				.define("rainbowMode", true);

		particleEffectEnabled = builder
				.comment("启用彩虹粒子特效")
				.translation("productivebeesgenesis.configuration.rainbow_effects.particleEffectEnabled")
				.define("particleEffectEnabled", true);

		particleCount = builder
				.comment("每个tick生成的粒子数量")
				.translation("productivebeesgenesis.configuration.rainbow_effects.particleCount")
				.defineInRange("particleCount", 1, 1, 20);

		glowEnabled = builder
				.comment("启用光晕效果")
				.translation("productivebeesgenesis.configuration.rainbow_effects.glowEnabled")
				.define("glowEnabled", true);

		builder.pop(); // rainbow_effects

		// MEK离心机端口可视化配置
		builder.comment("通用机械离心机端口可视化设置").push("mek_port_visualization");

		showPortColors = builder
				.comment("手持配置器时显示端口颜色")
				.translation("productivebeesgenesis.configuration.mek_port_visualization.showPortColors")
				.define("showPortColors", true);

		portColorRenderRange = builder
				.comment("端口颜色渲染范围（方块距离）")
				.translation("productivebeesgenesis.configuration.mek_port_visualization.portColorRenderRange")
				.defineInRange("portColorRenderRange", 16, 4, 32);

		builder.pop(); // mek_port_visualization

		// PB 自定义窗口位置持久化
		windowPositions.registerAll(builder);
	}

	synchronized void bind(CommentedConfig config) {
		loaded = config;
	}

	/**
	 * Forge 47 uses a NightConfig autosaving root. Each ConfigValue.set writes the entire file,
	 * so a watcher can clear the tree while the next field is being set. Publish one complete
	 * file, then update the existing nested sections without triggering another autosave.
	 */
	public synchronized boolean update(Map<? extends ForgeConfigSpec.ConfigValue<?>, ?> changes) {
		if (!ModConfig.CLIENT_SPEC.isLoaded() || loaded == null) return false;
		try {
			return update(ModConfig.CLIENT_SPEC, loaded, changes);
		} catch (IOException | RuntimeException error) {
			LoggerFactory.getLogger(ClientConfig.class).warn("无法保存客户端配置", error);
			return false;
		}
	}

	static boolean update(ForgeConfigSpec spec, CommentedConfig config,
			Map<? extends ForgeConfigSpec.ConfigValue<?>, ?> changes) throws IOException {
		boolean changed = false;
		for (var change : changes.entrySet()) {
			var path = change.getKey().getPath();
			ForgeConfigSpec.ValueSpec rule = spec.getSpec().get(path);
			if (path.size() < 2 || spec.getValues().get(path) != change.getKey() || !config.contains(path)
					|| rule == null || !rule.test(change.getValue())) return false;
			changed |= !Objects.equals(config.get(path), change.getValue());
		}
		if (!changed) return true;
		if (config instanceof FileConfig file) {
			var path = file.getNioPath();
			CommentedConfig snapshot = ClientConfigMigrationService.parse(path);
			// A partial external write can be valid TOML. Never replace a truncated config with a few fields.
			if (!complete(spec.getValues(), snapshot)) return false;
			changes.forEach((key, value) -> snapshot.set(key.getPath(), value));
			ClientConfigMigrationService.writeAtomically(path, snapshot);
		}
		changes.forEach((key, value) -> {
			var path = key.getPath();
			CommentedConfig section = config.get(path.subList(0, path.size() - 1));
			section.set(path.get(path.size() - 1), value);
			key.clearCache();
		});
		return true;
	}

	private static boolean complete(UnmodifiableConfig schema, CommentedConfig snapshot) {
		for (var entry : schema.entrySet()) {
			if (entry.getValue() instanceof UnmodifiableConfig section) {
				if (!complete(section, snapshot)) return false;
			} else if (entry.getValue() instanceof ForgeConfigSpec.ConfigValue<?> key
					&& !snapshot.contains(key.getPath())) return false;
		}
		return true;
	}
}
