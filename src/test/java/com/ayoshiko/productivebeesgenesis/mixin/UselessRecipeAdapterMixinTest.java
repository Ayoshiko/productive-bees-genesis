package com.ayoshiko.productivebeesgenesis.mixin;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 锁定可选 Useless 配方适配器的启动兼容边界。 */
class UselessRecipeAdapterMixinTest {

	private static final String SOURCE_ROOT = "src/main/java/com/ayoshiko/productivebeesgenesis/";

	@Test
	@DisplayName("Useless 改变配方适配器调用点时不应阻止整合包启动")
	void optionalAdapterCallSiteMayBeAbsentWithoutAbortingStartup() throws Exception {
		String mixin = Files.readString(Path.of(SOURCE_ROOT + "mixin/recipe/UselessPbRecipeAdapterMixin.java"));
		assertTrue(mixin.contains("@Pseudo"), "可选目标类不存在时，Useless 适配器 Mixin 必须允许跳过");
		assertTrue(mixin.contains("@WrapOperation") && mixin.contains("require = 0"),
				"Useless 重构后可能不再直接调用 PB 流体 getter，缺少调用点时不得让启动失败");
		assertTrue(mixin.contains("fluidOutput == null ? Pair.of(Fluids.EMPTY, 0) : fluidOutput"),
				"旧版适配器仍需把 PB 的空流体结果转换为空配对");

		String config = Files.readString(Path.of("src/main/resources/productivebeesgenesis.mixins.json"));
		assertTrue(config.contains("\"recipe.UselessPbRecipeAdapterMixin\""),
				"兼容 Mixin 必须保留在主配置中，才能服务仍包含旧调用点的适配器");

		String plugin = Files.readString(Path.of(SOURCE_ROOT + "mixin/MixinConfigPlugin.java"));
		assertTrue(plugin.contains("simpleName.equals(\"UselessPbRecipeAdapterMixin\")")
				&& plugin.contains("isModLoaded(\"useless_mod\")"),
				"该 Mixin 只能在可选 Useless 模组加载时应用");
	}
}
