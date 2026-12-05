package com.ayoshiko.productivebeesgenesis.mixin.client;

import com.ayoshiko.productivebeesgenesis.client.resource.ResourceBeeTooltip;
import com.ayoshiko.productivebeesgenesis.client.screen.authoring.BeeDesignerClient;
import cy.jdkdigital.productivebees.common.crafting.ingredient.BeeIngredient;
import cy.jdkdigital.productivebees.compat.jei.ProductiveBeesJeiPlugin;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.ingredients.IIngredientType;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.gui.ingredients.IngredientFilter;
import net.minecraft.locale.Language;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** 名称代际只触发内容比较；实际改名优先沿 JEI 材料刷新入口更新。 */
@Mixin(value = IngredientFilter.class, remap = false)
public abstract class JeiLanguageIndexMixin {
	@Unique
	private static final Method productivebeesgenesis$REFRESH_INGREDIENTS = productivebeesgenesis$findRefreshMethod();
	@Unique
	private Language productivebeesgenesis$indexedLanguage;
	@Unique
	private Language productivebeesgenesis$indexedResourceLanguage;
	@Unique
	private long productivebeesgenesis$indexedNamesGeneration;
	@Unique
	private long productivebeesgenesis$indexedResourceGeneration;
	@Unique
	private Map<ResourceLocation, List<String>> productivebeesgenesis$indexedBeeNames;

	@Shadow
	@Final
	private IIngredientManager ingredientManager;

	@Shadow
	public abstract void rebuildItemFilter();

	@Inject(method = {"<init>", "rebuildItemFilter"}, at = @At("RETURN"))
	private void productivebeesgenesis$rememberLanguage(CallbackInfo callback) {
		productivebeesgenesis$indexedLanguage = Language.getInstance();
		productivebeesgenesis$indexedResourceLanguage = BeeDesignerClient.resourceLanguage();
		productivebeesgenesis$indexedNamesGeneration = BeeDesignerClient.registeredNamesGeneration();
		productivebeesgenesis$indexedResourceGeneration = BeeDesignerClient.resourceNamesGeneration();
		productivebeesgenesis$indexedBeeNames = productivebeesgenesis$searchNames();
	}

	// getElements 是各版共用的查询入口，新版的搜索补全还可单独读取元素信息。
	@Inject(method = {"getElements()Ljava/util/List;", "getAllElementInfos()Ljava/util/Collection;"}, at = @At("HEAD"))
	private void productivebeesgenesis$refreshLanguageIndex(CallbackInfoReturnable<?> callback) {
		Language language = Language.getInstance();
		long namesGeneration = BeeDesignerClient.registeredNamesGeneration();
		long resourceGeneration = BeeDesignerClient.resourceNamesGeneration();
		if (productivebeesgenesis$indexedLanguage == language && productivebeesgenesis$indexedNamesGeneration == namesGeneration
				&& productivebeesgenesis$indexedResourceGeneration == resourceGeneration) {
			return;
		}

		Language resourceLanguage = BeeDesignerClient.resourceLanguage();
		boolean translationsChanged = productivebeesgenesis$indexedResourceLanguage != resourceLanguage
				&& !productivebeesgenesis$indexedResourceLanguage.getLanguageData().equals(resourceLanguage.getLanguageData());
		Map<ResourceLocation, List<String>> nextNames = productivebeesgenesis$searchNames();
		List<BeeIngredient> changed = ingredientManager.getAllIngredients(ProductiveBeesJeiPlugin.BEE_INGREDIENT).stream()
				.filter(bee -> !nextNames.get(bee.getBeeType()).equals(productivebeesgenesis$indexedBeeNames.get(bee.getBeeType())))
				.toList();
		// 先发布本次比较结果，JEI 的刷新通知可能立即触发另一条查询。
		productivebeesgenesis$indexedLanguage = language;
		productivebeesgenesis$indexedResourceLanguage = resourceLanguage;
		productivebeesgenesis$indexedNamesGeneration = namesGeneration;
		productivebeesgenesis$indexedResourceGeneration = resourceGeneration;
		productivebeesgenesis$indexedBeeNames = nextNames;

		if (translationsChanged || !changed.isEmpty() && productivebeesgenesis$REFRESH_INGREDIENTS == null) {
			// 全局翻译确实改变，或旧版 JEI 尚无材料刷新 API 时，才需要原生全量重建。
			rebuildItemFilter();
		} else if (!changed.isEmpty()) {
			productivebeesgenesis$refreshIngredients(ProductiveBeesJeiPlugin.BEE_INGREDIENT, changed);
			Set<ResourceLocation> changedIds = changed.stream().map(BeeIngredient::getBeeType).collect(Collectors.toSet());
			var items = ingredientManager.getAllIngredients(VanillaTypes.ITEM_STACK).stream()
					.filter(stack -> changedIds.contains(ResourceBeeTooltip.beeType(stack))).toList();
			if (!items.isEmpty()) {
				productivebeesgenesis$refreshIngredients(VanillaTypes.ITEM_STACK, items);
			}
		}
	}

	@Unique
	private Map<ResourceLocation, List<String>> productivebeesgenesis$searchNames() {
		Map<ResourceLocation, List<String>> names = new HashMap<>();
		var helper = ingredientManager.getIngredientHelper(ProductiveBeesJeiPlugin.BEE_INGREDIENT);
		for (BeeIngredient bee : ingredientManager.getAllIngredients(ProductiveBeesJeiPlugin.BEE_INGREDIENT)) {
			List<String> searchNames = new ArrayList<>(BeeDesignerClient.registeredSearchNames(bee.getBeeType().toString()));
			searchNames.add(helper.getDisplayName(bee));
			if (BeeDesignerClient.retired(bee.getBeeType().toString())) {
				searchNames.add(Language.getInstance().getOrDefault("designer.retired_item"));
			}
			names.put(bee.getBeeType(), searchNames);
		}
		return names;
	}

	@Unique
	private static Method productivebeesgenesis$findRefreshMethod() {
		try {
			return IIngredientManager.class.getMethod("refreshIngredientsAtRuntime", IIngredientType.class, Collection.class);
		} catch (NoSuchMethodException legacyJei) {
			// 仍支持的 JEI 19.36/19.39 没有此 API，实际改名沿原重建入口更新。
			return null;
		}
	}

	@Unique
	private <T> void productivebeesgenesis$refreshIngredients(IIngredientType<T> type, Collection<T> ingredients) {
		try {
			productivebeesgenesis$REFRESH_INGREDIENTS.invoke(ingredientManager, type, ingredients);
		} catch (IllegalAccessException | InvocationTargetException failure) {
			throw new IllegalStateException("JEI ingredient name refresh failed", failure);
		}
	}
}
