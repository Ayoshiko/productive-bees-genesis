package com.ayoshiko.productivebeesgenesis.client.jei;

import com.ayoshiko.productivebeesgenesis.util.DevLog;
import cy.jdkdigital.productivebees.compat.jei.ingredients.BeeIngredient;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeType;
import net.minecraft.FieldsAreNonnullByDefault;
import net.minecraft.MethodsReturnNonnullByDefault;

import javax.annotation.ParametersAreNonnullByDefault;

import java.lang.reflect.Method;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Array;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
	 * JEI 配方隐藏工具类
	 * <p>
	 * 将 {@link ProductiveBeesGenesisJEI} 中通过反射隐藏蜜蜂相关配方的逻辑抽取为独立工具类，
	 * 消除 4 个高度重复的 try-catch 块，遵循下述设计原则：
	 * <ul>
	 *   <li>SRP — 仅负责配方隐藏的反射逻辑，不涉及 JEI 插件生命周期</li>
	 *   <li>DIP — 通过参数传入 {@link IRecipeManager}、插件类与字段名，不依赖具体插件实现</li>
	 *   <li>性能 — 使用 {@link #METHODS_CACHE} 缓存反射方法数组，避免每个配方重复调用 {@link Class#getMethods()}</li>
	 * </ul>
	 * <br/>
	 * 线程安全：{@link #METHODS_CACHE} 使用 {@link ConcurrentHashMap}，JEI 初始化与配方重载并发安全。
	 */
@ParametersAreNonnullByDefault
@FieldsAreNonnullByDefault
@MethodsReturnNonnullByDefault
public final class JeiRecipeHider {

	/**
	 * 反射方法数组缓存
	 * <p>
	 * {@link Class#getMethods()} 涉及大量反射拷贝，每个配方重复调用开销较大。
	 * 缓存按配方 Class 复用 Method[]，避免重复反射。
	 * 使用 {@link ConcurrentHashMap} 保证 JEI 初始化与配方重载并发安全。
	 */
	private static final Map<Class<?>, Method[]> METHODS_CACHE = new ConcurrentHashMap<>();
	private static final Map<Class<?>, Field[]> FIELDS_CACHE = new ConcurrentHashMap<>();

	/** 工具类禁止实例化 */
	private JeiRecipeHider() {
	}

	/**
	 * 通过反射从 ProductiveBeesJeiPlugin 获取指定 RecipeType 并隐藏匹配配方
	 * <p>
	 * 反射获取 {@code pluginClass} 的静态字段 {@code fieldName}，若结果为 {@link RecipeType}
	 * 则调用 {@link #hideRecipesByBeeType} 隐藏输出为目标蜜蜂的所有配方。
	 * 反射异常仅记录日志，不向上抛出，避免单个字段失败影响其他字段处理。
	 *
	 * @param recipeManager JEI 配方管理器
	 * @param pluginClass   ProductiveBeesJeiPlugin 类
	 * @param fieldName     RecipeType 静态字段名
	 * @param recipeLabel   配方类型中文名（用于日志，如 "钓鱼"、"繁殖"）
	 * @param beeTypeString 要隐藏的蜜蜂类型字符串
	 */
	public static void hideRecipesByReflection(
			IRecipeManager recipeManager,
			Class<?> pluginClass,
			String fieldName,
			String recipeLabel,
			String beeTypeString) {
		try {
			var recipeType = pluginClass.getField(fieldName).get(null);
			if (recipeType instanceof RecipeType<?> type) {
				hideRecipesByBeeType(recipeManager, type, beeTypeString);
			}
		} catch (Exception e) {
			DevLog.warn("jei", "无法隐藏万象创世{}配方: {}", recipeLabel, e.getMessage());
		}
	}

	/**
	 * 隐藏指定 RecipeType 中输出为目标蜜蜂的所有配方
	 * <p>
	 * 遍历该类型的所有配方，通过 {@link #isRecipeForBeeType} 过滤出涉及目标蜜蜂的配方并隐藏。
	 * 异常仅记录日志，不向上抛出。
	 *
	 * @param recipeManager JEI 配方管理器
	 * @param recipeType    JEI 配方类型
	 * @param beeTypeString 目标蜜蜂类型字符串
	 */
	@SuppressWarnings("unchecked")
	public static <T> void hideRecipesByBeeType(
			IRecipeManager recipeManager,
			RecipeType<T> recipeType,
			String beeTypeString) {
		try {
			var recipeLookup = recipeManager.createRecipeLookup(recipeType);
			if (recipeLookup == null) {
				return;
			}

			List<T> recipesToHide = recipeLookup.get()
					.filter(recipe -> isRecipeForBeeType(recipe, beeTypeString))
					.map(recipe -> (T) recipe)
					.toList();

			if (!recipesToHide.isEmpty()) {
				recipeManager.hideRecipes(recipeType, recipesToHide);
			}
		} catch (Exception e) {
			DevLog.warn("jei", "隐藏配方时出错: {}", e.getMessage());
		}
	}

	/**
	 * 反射检查配方是否涉及目标蜜蜂类型
	 * <p>
	 * 检查 getter 以及配方公开字段中的蜜蜂材料。PB 12 将结果保存在 public Lazy 字段，
	 * 例如繁殖配方的 offspring、转化配方的 result 和生成配方的 output。
	 * 同时检查列表和 {@code Supplier<BeeIngredient>}，以覆盖繁殖与生成配方的列表结果。
	 * <p>
	 * 性能优化：使用 {@link #METHODS_CACHE} 缓存 {@link Class#getMethods()} 结果，
	 * 避免每个配方重复反射拷贝方法数组。
	 *
	 * @param recipe        配方对象
	 * @param beeTypeString 目标蜜蜂类型字符串
	 * @return true 表示配方涉及目标蜜蜂
	 */
	public static boolean isRecipeForBeeType(Object recipe, String beeTypeString) {
		if (recipe == null) {
			return false;
		}

		try {
			Method[] methods = METHODS_CACHE.computeIfAbsent(recipe.getClass(), Class::getMethods);
			for (Method method : methods) {
				String methodName = method.getName();
				if (methodName.equals("getResultBee") || methodName.equals("getOutputBee")
						|| methodName.equals("getBee") || methodName.equals("result")
						|| methodName.equals("output")) {
					if (containsBee(method.invoke(recipe), beeTypeString,
							Collections.newSetFromMap(new IdentityHashMap<>()), 0)) return true;
				}
			}
		} catch (Exception e) {
			// DevLog 节流日志便于排查（JEI 反射路径，避免刷屏）
			DevLog.warn("jei", "isRecipeForBeeType 反射检查异常: {}", e.toString());
		}

		for (Field field : FIELDS_CACHE.computeIfAbsent(recipe.getClass(), Class::getFields)) {
			if (Modifier.isStatic(field.getModifiers())) continue;
			try {
				if (containsBee(field.get(recipe), beeTypeString,
						Collections.newSetFromMap(new IdentityHashMap<>()), 0)) return true;
			} catch (IllegalAccessException e) {
				DevLog.warn("jei", "无法检查蜜蜂配方字段 {}: {}", field.getName(), e.toString());
			}
		}
		return false;
	}

	private static boolean containsBee(Object value, String beeTypeString, java.util.Set<Object> visited, int depth) {
		if (value == null || depth > 4 || !visited.add(value)) return false;
		if (value instanceof BeeIngredient bee) {
			var beeType = bee.getBeeType();
			return beeType != null && beeTypeString.equals(beeType.toString());
		}
		if (value instanceof java.util.function.Supplier<?> supplier) {
			return containsBee(supplier.get(), beeTypeString, visited, depth + 1);
		}
		if (value instanceof Iterable<?> values) {
			for (Object element : values) {
				if (containsBee(element, beeTypeString, visited, depth + 1)) return true;
			}
		} else if (value.getClass().isArray()) {
			for (int index = 0; index < Array.getLength(value); index++) {
				if (containsBee(Array.get(value, index), beeTypeString, visited, depth + 1)) return true;
			}
		}
		return false;
	}
}
