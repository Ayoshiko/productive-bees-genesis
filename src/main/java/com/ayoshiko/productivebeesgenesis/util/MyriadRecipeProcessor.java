package com.ayoshiko.productivebeesgenesis.util;

import com.ayoshiko.productivebeesgenesis.MyriadCreationsEventHandler;
import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.port.RecipeHolder;
import cy.jdkdigital.productivebees.common.recipe.AdvancedBeehiveRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeBreedingRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeConversionRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeFishingRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeSpawningRecipe;
import cy.jdkdigital.productivebees.compat.jei.ingredients.BeeIngredient;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraftforge.common.util.Lazy;

import java.util.Map;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
	 * 万象创世单配方处理器
	 * <br/>
	 * 从 {@link BeeRecipeReloader} 抽离，负责处理单个配方的修改/移除决策。
	 * <p>
	 * 处理 5 种 PB 配方类型：
	 * <ul>
	 *   <li>{@link BeeFishingRecipe} — 钓鱼配方：修改概率与群系，或禁用</li>
	 *   <li>{@link BeeBreedingRecipe} — 繁殖配方：修改亲代，或禁用</li>
	 *   <li>{@link BeeSpawningRecipe} — 蜂巢生成配方：修改蜂巢物品与群系，或禁用</li>
	 *   <li>{@link BeeConversionRecipe} — 蜜蜂转化配方：用其他物品转化获得万象创世，或禁用</li>
	 *   <li>{@link AdvancedBeehiveRecipe} — 蜜蜂产出配方：万象创世蜜脾产出参数，或禁用</li>
	 * </ul>
	 * 返回值约定：
	 * <ul>
	 *   <li>null — 移除该配方</li>
	 *   <li>原 holder — 保留该配方不变</li>
	 *   <li>新 holder — 替换为新配方</li>
	 * </ul>
	 */
public final class MyriadRecipeProcessor {

	private final RecipeIngredientFactory ingredientFactory;

	/**
	 * @param ingredientFactory 配方 Ingredient 工厂（持有 registryAccess）
	 */
	public MyriadRecipeProcessor(RecipeIngredientFactory ingredientFactory) {
		this.ingredientFactory = ingredientFactory;
	}

	/**
	 * 处理单个配方，返回 null 表示移除，返回原 holder 表示保留，返回新 holder 表示替换
	 */
	@SuppressWarnings("unchecked")
	public Recipe<?> processRecipe(Recipe<?> holder) {
		Recipe<?> recipe = holder;

		// 钓鱼配方：修改概率与群系，或禁用
		if (recipe instanceof BeeFishingRecipe fishing) {
			return processFishingRecipe(holder, fishing);
		}

		// 繁殖配方：修改亲代，或禁用
		if (recipe instanceof BeeBreedingRecipe breeding) {
			return processBreedingRecipe(holder, breeding);
		}

		// 蜂巢生成配方：修改蜂巢物品与群系，或禁用
		if (recipe instanceof BeeSpawningRecipe spawning) {
			return processSpawningRecipe(holder, spawning);
		}

		// 蜜蜂转化配方：用其他物品转化获得万象创世，或禁用
		if (recipe instanceof BeeConversionRecipe conversion) {
			return processConversionRecipe(holder, conversion);
		}

		// 蜜蜂产出配方：万象创世蜜脾产出参数，或禁用
		if (recipe instanceof AdvancedBeehiveRecipe produce) {
			return processProduceRecipe(holder, produce);
		}

		return holder;
	}

	Recipe<?> processRecipe(Recipe<?> holder, java.util.Set<net.minecraft.resources.ResourceLocation> custom) {
		if (custom.contains(holder.getId())) {
			if (!MyriadCreationsEventHandler.isMyriadCreationsEnabled()
					&& holder instanceof BeeSpawningRecipe spawning) {
				return withoutMyriad(spawning);
			}
			return MyriadCreationsEventHandler.isMyriadCreationsEnabled() ? holder : null;
		}
		return processRecipe(holder);
	}

	private static BeeSpawningRecipe withoutMyriad(BeeSpawningRecipe recipe) {
		var filtered = MyriadRecipeGate.withoutMyriad(RecipeHolder.of(recipe));
		return filtered == null ? null : filtered.value();
	}

	/** 处理钓鱼配方 */
	private Recipe<?> processFishingRecipe(Recipe<?> holder, BeeFishingRecipe fishing) {
		if (!isMyriadcreations(fishing.output)) {
			return holder;
		}
		// 总开关禁用时移除所有万象创世配方
		if (!MyriadCreationsEventHandler.isMyriadCreationsEnabled()) {
			return null;
		}
		if (!ModConfig.SERVER.fishingEnabled.get()) {
			return null;
		}
		Optional<HolderSet<Biome>> biomes = ingredientFactory.createBiomeHolderSet(ModConfig.SERVER.fishingBiomes.get());
		if (biomes.isEmpty()) {
			ProductiveBeesGenesis.LOGGER.warn("万象钓鱼配方 '{}' 的群系限制 {} 无效，已停用该配方",
					holder.getId(), ModConfig.SERVER.fishingBiomes.get());
			return null;
		}
		// PB12 直接比较完整的群系 ID，不能把已跳过的无效条目或未补全命名空间的短名传回去。
		List<String> ids = biomes.get().stream()
				.map(biome -> biome.unwrapKey().orElseThrow().location().toString()).toList();
		return new BeeFishingRecipe(holder.getId(), fishing.output, ids, ModConfig.SERVER.fishingChance.get());
	}

	/** 处理繁殖配方 */
	private Recipe<?> processBreedingRecipe(Recipe<?> holder, BeeBreedingRecipe breeding) {
		// 检查 offspring、parent1 或 parent2 是否涉及万象创世蜜蜂
		boolean involvesMyriadCreations = isMyriadcreations(breeding.offspring)
				|| breeding.ingredients.stream().anyMatch(MyriadRecipeProcessor::isMyriadcreations);
		if (!involvesMyriadCreations) {
			return holder;
		}
		// 总开关禁用时移除所有涉及万象创世的繁殖配方
		if (!MyriadCreationsEventHandler.isMyriadCreationsEnabled()) {
			return null;
		}
		// 只有 offspring 是万象创世时才修改亲代配置
		if (!isMyriadcreations(breeding.offspring)) {
			return holder;
		}
		if (!ModConfig.SERVER.breedingEnabled.get()) {
			return null;
		}
		Lazy<BeeIngredient> parent1 = RecipeIngredientFactory.getBeeIngredient(ModConfig.SERVER.breedingParent1.get());
		Lazy<BeeIngredient> parent2 = RecipeIngredientFactory.getBeeIngredient(ModConfig.SERVER.breedingParent2.get());
		BeeBreedingRecipe newRecipe = new BeeBreedingRecipe(holder.getId(), List.of(parent1, parent2), breeding.offspring);
		return newRecipe;
	}

	/** 处理蜂巢生成配方 */
	private Recipe<?> processSpawningRecipe(Recipe<?> holder, BeeSpawningRecipe spawning) {
		if (!containsMyriadcreations(spawning.output)) {
			return holder;
		}
		// 共享蜂巢只去除万象结果，其它结果沿用原材料与群系条件。
		if (!MyriadCreationsEventHandler.isMyriadCreationsEnabled() || !ModConfig.SERVER.spawningEnabled.get()) {
			return withoutMyriad(spawning);
		}
		Ingredient ingredient = RecipeIngredientFactory.createIngredient(ModConfig.SERVER.spawningNest.get());
		String configuredBiomes = ModConfig.SERVER.spawningBiomes.get();
		String biomeSpec = "#c:is_plains".equals(configuredBiomes) ? "#forge:is_plains" : configuredBiomes;
		Optional<HolderSet<Biome>> biomes = ingredientFactory.createBiomeHolderSetFromString(biomeSpec);
		if (biomes.isEmpty()) {
			ProductiveBeesGenesis.LOGGER.warn("万象生成配方 '{}' 的群系限制 '{}' 无效，已移除万象结果",
					holder.getId(), ModConfig.SERVER.spawningBiomes.get());
			return withoutMyriad(spawning);
		}
		if (biomeSpec.startsWith("#")) {
			return new BeeSpawningRecipe(holder.getId(), ingredient, spawning.spawnItem, spawning.output, biomeSpec);
		}
		return new SingleBiomeSpawningRecipe(spawning, ingredient, biomes.get().get(0).unwrapKey().orElseThrow());
	}

	/** PB12 会将普通群系 ID 也解析为标签。仅对显式单群系改用注册键匹配，保留巢和蜂食判断。 */
	private static final class SingleBiomeSpawningRecipe extends BeeSpawningRecipe {
		private final ResourceKey<Biome> key;

		private SingleBiomeSpawningRecipe(BeeSpawningRecipe original, Ingredient nest, ResourceKey<Biome> key) {
			super(original.getId(), nest, original.spawnItem, original.output, key.location().toString());
			this.key = key;
		}

		@Override
		public boolean matches(ItemStack nest, ItemStack food, Holder<Biome> biome, Level level) {
			return ingredient.test(nest) && (food == ItemStack.EMPTY || spawnItem.test(food)) && biome.is(key);
		}
	}

	/** 处理蜜蜂转化配方 */
	private Recipe<?> processConversionRecipe(Recipe<?> holder, BeeConversionRecipe conversion) {
		if (MyriadRecipeGate.blocked(conversion)) {
			return null;
		}
		if (!isMyriadcreations(conversion.result)) {
			return holder;
		}
		// 总开关禁用时移除所有万象创世配方
		if (!MyriadCreationsEventHandler.isMyriadCreationsEnabled()) {
			return null;
		}
		if (!ModConfig.SERVER.conversionEnabled.get()) {
			return null;
		}
		Lazy<BeeIngredient> source = RecipeIngredientFactory.getBeeIngredient(ModConfig.SERVER.conversionSource.get());
		Lazy<BeeIngredient> result = RecipeIngredientFactory.getBeeIngredient(ModConfig.SERVER.conversionResult.get());
		Ingredient item = RecipeIngredientFactory.createIngredient(ModConfig.SERVER.conversionItem.get());
		float chance = ModConfig.SERVER.conversionChance.get().floatValue();
		BeeConversionRecipe newRecipe = new BeeConversionRecipe(holder.getId(), source, result, item, Math.round(chance * 100));
		return newRecipe;
	}

	/** 处理蜜蜂产出配方 */
	private Recipe<?> processProduceRecipe(Recipe<?> holder, AdvancedBeehiveRecipe produce) {
		if (!isMyriadcreations(produce.ingredient)) {
			return holder;
		}
		// 总开关禁用时移除所有万象创世配方
		if (!MyriadCreationsEventHandler.isMyriadCreationsEnabled()) {
			return null;
		}
		if (!ModConfig.SERVER.produceEnabled.get()) {
			return null;
		}
		Map<net.minecraft.world.item.crafting.Ingredient, IntArrayTag> outputs = RecipeIngredientFactory.createProduceOutputs();
		AdvancedBeehiveRecipe newRecipe = new AdvancedBeehiveRecipe(holder.getId(), produce.ingredient, outputs);
		return newRecipe;
	}

	/**
	 * 判断 BeeIngredient 供应商是否对应万象创世蜜蜂
	 */
	private static boolean isMyriadcreations(Supplier<BeeIngredient> supplier) {
		try {
			if (supplier == null) {
				return false;
			}
			// 缓存 supplier.get() 结果，避免重复求值（supplier 可能涉及懒加载）
			BeeIngredient ing = supplier.get();
			return ing != null && PBConstants.MYRIADCREATIONS_TYPE.equals(ing.getBeeType());
		} catch (Exception e) {
			ProductiveBeesGenesis.LOGGER.debug("解析蜜蜂类型供应商失败，返回 false", e);
			return false;
		}
	}

	/**
	 * 判断 BeeIngredient 供应商列表中是否包含万象创世蜜蜂
	 */
	private static boolean containsMyriadcreations(List<? extends Supplier<BeeIngredient>> outputs) {
		if (outputs == null || outputs.isEmpty()) {
			return false;
		}
		for (Supplier<BeeIngredient> supplier : outputs) {
			if (isMyriadcreations(supplier)) {
				return true;
			}
		}
		return false;
	}
}
