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

	@Test
	@DisplayName("Useless adapter compiles against the current 1.20.1 public API")
	void adapterUsesCurrentUselessRecipeHolderAndModeTypes() throws Exception {
		String adapter = Files.readString(Path.of(SOURCE_ROOT + "mek/ae2/UselessResourceRecipes.java"));
		assertTrue(adapter.contains("com.sorrowmist.useless.compat.forge1201.recipe.RecipeHolder"),
				"The current Useless API uses its Forge RecipeHolder contract");
		assertTrue(adapter.contains("com.sorrowmist.useless.api.enums.AlloyFurnaceMode"),
				"The recipe builder mode enum belongs to the public Useless API");
		assertTrue(!adapter.contains("CoreRecipeHolder") && !adapter.contains("uselesscore.api.enums.AlloyFurnaceMode"),
				"The adapter must not link the obsolete Useless Core API types");

		String inputs = Files.readString(Path.of("tools/forge_optional_compile_inputs.json"));
		assertTrue(inputs.contains("\"version\": \"20.2.5.6\"")
				&& inputs.contains("\"id\": \"useless_mod\"")
				&& inputs.contains("some-useless-things-1401600/10109291/"),
				"The pinned compile API must match CurseForge file 10109291 used by the runtime profile");

		String gradle = Files.readString(Path.of("build.gradle"));
		assertTrue(gradle.contains("runtimeOnly fg.deobf('curse.maven:some-useless-things-1401600:10109291')"),
				"Both opt-in Forge client profiles must install the official CurseForge release");
		assertTrue(!gradle.contains("local:useless-core-port"),
				"The official Useless Mod release does not require the legacy font-hook core");
	}
}
