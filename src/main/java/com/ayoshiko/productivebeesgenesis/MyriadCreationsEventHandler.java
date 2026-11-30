package com.ayoshiko.productivebeesgenesis;

import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.util.LogThrottle;
import com.ayoshiko.productivebeesgenesis.util.PBConstants;
import com.ayoshiko.productivebeesgenesis.util.PbDataComponents;
import cy.jdkdigital.productivebees.init.ModItems;
import cy.jdkdigital.productivelib.common.block.entity.InventoryHandlerHelper;
import net.minecraft.FieldsAreNonnullByDefault;
import net.minecraft.MethodsReturnNonnullByDefault;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraftforge.event.TickEvent.ServerTickEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod.EventBusSubscriber;
import net.minecraftforge.items.IItemHandlerModifiable;

import javax.annotation.ParametersAreNonnullByDefault;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
	 * 万象创世蜜蜂事件处理器
	 * <br/>
	 * 负责：
	 * <ol>
	 *   <li>蜜蜂类型缓存管理（首次加载及配置/数据重载时刷新）— 委托给 {@link MyriadBeeTypeCache}</li>
	 *   <li>随机蜜脾/蜜脾块生成（供Mixin调用）— 委托给 {@link RandomHoneycombSelector}</li>
	 *   <li>离心机追加产出逻辑 + 空转拦截 — 委托给 {@link CombBlockCheckCache}</li>
	 * </ol>
	 * <p>
	 * 公共逻辑继承自 {@link AbstractCombEventHandler}，本类仅保留万象创世特有的：
	 * <ul>
	 *   <li>配置文件黑白名单过滤（在 {@link MyriadBeeTypeCache} 中实现）</li>
	 *   <li>基于 bee_type 数据组件的类型判断</li>
	 * </ul>
	 * <p>
	 * 注：万象创世蜜蜂使用 PB 的 configurable_honeycomb + bee_type 数据组件携带类型信息，
	 * 不自动生成 configurable_honeycomb（createComb: false），与原 PB 体系兼容。
	 * <p>
	 * <b>职责分离</b>（v1.5.3 拆分）：
	 * <ul>
	 *   <li>{@link MyriadBeeTypeCache} — 蜜蜂类型缓存生命周期管理</li>
	 *   <li>{@link RandomHoneycombSelector} — 随机蜜脾/蜜脾块生成</li>
	 *   <li>{@link MyriadSelectionCache} — 类型选择缓存</li>
	 *   <li>{@link CombBlockCheckCache} — 空转拦截缓存</li>
	 * </ul>
	 * 本类仅作为事件订阅入口 + 公共 API 转发层。
	 */
@EventBusSubscriber(modid = ProductiveBeesGenesis.MOD_ID)
@ParametersAreNonnullByDefault
@FieldsAreNonnullByDefault
@MethodsReturnNonnullByDefault
public final class MyriadCreationsEventHandler extends AbstractCombEventHandler {

	/**
	 * 按 handler 实例存储空转拦截缓存，避免多机器场景下缓存互相覆盖
	 * <p>
	 * 使用 {@link Collections#synchronizedMap} 包装的 {@link WeakHashMap}：
	 * <ul>
	 *   <li>WeakHashMap 的 key 为弱引用，handler 与 BlockEntity 生命周期绑定，
	 *       BlockEntity 被 GC 时 handler 也会被 GC，缓存条目自动被回收，避免内存泄漏</li>
	 *   <li>synchronizedMap 提供线程安全访问，复合操作在 {@link CombBlockCheckCache#checkBlockOperation}
	 *       内通过 synchronized 块保护</li>
	 * </ul>
	 */
	private static final Map<IItemHandlerModifiable, CombBlockCheckCache.BlockCheckCache> BLOCK_CHECK_CACHES =
			Collections.synchronizedMap(new WeakHashMap<>());

	/** 类型检查异常日志冷却器（静态上下文使用 ms 模式，避免高频类型判断异常刷屏） */
	private static final LogThrottle typeCheckThrottle = new LogThrottle();

	// ========== 事件订阅 ==========

	/** 服务器 tick 事件 — 仅在首次加载或缓存失效后重建蜜蜂类型缓存 */
	@SubscribeEvent
	public static void onServerTick(ServerTickEvent event) {
        if (event.phase != net.minecraftforge.event.TickEvent.Phase.END) return;
        if (event.phase != net.minecraftforge.event.TickEvent.Phase.END) return;
		// 万象创世功能被禁用时，跳过缓存更新
		if (!isMyriadCreationsEnabled()) return;
		if (MyriadBeeTypeCache.onServerTick()) {
			MyriadBeeTypeCache.updateBeeTypeCache(net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer().overworld());
		}
	}

	/** 服务器停止事件 — 清理static缓存防止内存泄漏 */
	@SubscribeEvent
	public static void onServerStopped(ServerStoppedEvent event) {
		clearAllCaches();
	}

	/**
	 * 清理所有静态缓存 — 服务器停止或外部需要主动清理时调用
	 * <br/>
	 * 公开方法供 {@link ProductiveBeesGenesis#onServerStopped} 显式调用，
	 * 确保即使 @SubscribeEvent 注解失效（例如类未注册到事件总线）也能清理。
	 */
	public static void clearAllCaches() {
		CombBlockCheckCache.clearCaches(BLOCK_CHECK_CACHES);
		MyriadBeeTypeCache.clearAll();
	}

	/**
	 * 查询万象创世类型缓存预热是否完成（SubTask 1.2 + 1.4）
	 * <br/>
	 * 供 {@link com.ayoshiko.productivebeesgenesis.mek.MyriadCreationsHandler} 在缓存为空时区分：
	 * <ul>
	 *   <li>{@code false} — 预热未完成，"缓存未就绪"（info 级别日志）</li>
	 *   <li>{@code true} — 蜜蜂数据已就绪，当前过滤结果合法为空</li>
	 * </ul>
	 *
	 * @return true 如果预热阶段已完成（无论缓存是否非空）
	 */
	public static boolean isBeeTypeCacheWarmupComplete() {
		return MyriadBeeTypeCache.isWarmupComplete();
	}

	/**
	 * 失效过滤缓存（Task 15）。
	 * <br/>
	 * 在 {@code ModConfigEvent.Reloading} 监听器中调用，使基于配置过滤的蜜蜂类型缓存
	 * 立即失效。配置重载后过滤模式或过滤列表可能变化，缓存中的蜜蜂类型集合已过期，
	 * 必须主动失效让下次 {@link #onServerTick} 重建缓存反映最新配置。
	 */
	public static void invalidateFilterCache() {
		MyriadBeeTypeCache.invalidate();
	}

	// ========== 随机蜜脾生成（委托给 RandomHoneycombSelector）==========

	/** 获取随机蜜脾（排除万象创世自身） */
	public static ItemStack getRandomHoneycomb() {
		if (!isMyriadCreationsEnabled()) return ItemStack.EMPTY;
		return RandomHoneycombSelector.generateRandomHoneycomb(MyriadBeeTypeCache.cachedHoneycombTemplates());
	}

	/** 获取随机蜜脾块 */
	public static ItemStack getRandomCombBlock() {
		if (!isMyriadCreationsEnabled()) return ItemStack.EMPTY;
		return RandomHoneycombSelector.generateRandomCombBlock(MyriadBeeTypeCache.cachedCombBlockTemplates());
	}

	/** 批量获取随机蜜脾 */
	public static List<ItemStack> getRandomHoneycombs(int count) {
		if (!isMyriadCreationsEnabled()) return List.of();
		return RandomHoneycombSelector.generateRandomHoneycombs(count, MyriadBeeTypeCache.cachedHoneycombTemplates());
	}

	/** 批量获取随机蜜脾块 */
	public static List<ItemStack> getRandomCombBlocks(int count) {
		if (!isMyriadCreationsEnabled()) return List.of();
		return RandomHoneycombSelector.generateRandomCombBlocks(count, MyriadBeeTypeCache.cachedCombBlockTemplates());
	}

	/** 批量追加随机蜜脾到输出列表 */
	public static void appendRandomHoneycombs(List<ItemStack> out, int count) {
		if (!isMyriadCreationsEnabled()) return;
		RandomHoneycombSelector.appendRandomHoneycombs(out, count, MyriadBeeTypeCache.cachedHoneycombTemplates());
	}

	/** 批量追加随机蜜脾块到输出列表 */
	public static void appendRandomCombBlocks(List<ItemStack> out, int count) {
		if (!isMyriadCreationsEnabled()) return;
		RandomHoneycombSelector.appendRandomCombBlocks(out, count, MyriadBeeTypeCache.cachedCombBlockTemplates());
	}

	/**
	 * 获取聚合后的随机蜜脾（最多 9 种类型，每种 1~2 个 stack）
	 */
	public static List<ItemStack> getAggregatedRandomHoneycombs(int totalCount, RandomSource random) {
		if (!isMyriadCreationsEnabled()) return List.of();
		MyriadBeeTypeCache.BeeTypeCacheSnapshot snap = MyriadBeeTypeCache.snapshot();
		return RandomHoneycombSelector.generateAggregatedStacks(
				totalCount, snap, false, random);
	}

	/**
	 * 获取聚合后的随机蜜脾块（最多 9 种类型，每种 1~2 个 stack）
	 */
	public static List<ItemStack> getAggregatedRandomCombBlocks(int totalCount, RandomSource random) {
		if (!isMyriadCreationsEnabled()) return List.of();
		MyriadBeeTypeCache.BeeTypeCacheSnapshot snap = MyriadBeeTypeCache.snapshot();
		return RandomHoneycombSelector.generateAggregatedStacks(
				totalCount, snap, true, random);
	}

	/**
	 * 向输出列表追加指定数量的万象创世蜜脾（聚合为不超过 64 的 stack）
	 */
	public static void appendMyriadHoneycombStacks(List<ItemStack> out, int count) {
		if (!isMyriadCreationsEnabled()) return;
		if (count <= 0) return;
		Item item = ModItems.CONFIGURABLE_HONEYCOMB.get();
		while (count > 0) {
			int stackSize = Math.min(64, count);
			ItemStack stack = new ItemStack(item, stackSize);
			PbDataComponents.setBeeType(stack, PBConstants.MYRIADCREATIONS_TYPE);
			out.add(stack);
			count -= stackSize;
		}
	}

	// ========== 类型判断 ==========

	/** 检查物品是否为万象创世蜜脾或蜜脾块 */
	public static boolean isMyriadCreationsItem(ItemStack stack) {
		return isMyriadCreationsHoneycomb(stack) || isMyriadCreationsCombBlock(stack);
	}

	/**
	 * 万象创世功能是否启用的缓存值（volatile 读取避免重复配置查询）
	 * <br/>
	 * processPbRecipesAndUpdate 每 tick 调 32 次（16 myriad + 16 comb）isMyriadCreationsEnabled()，
	 * 每次需 2 次 volatile read（ForgeConfigSpec.isLoaded + myraidConfigValue.get()）。
	 * 缓存到 volatile 字段后单次访问仅 1 次 volatile read，
	 * 配置加载和重载时通过 {@link #invalidateEnabledCache()} 同步更新。
	 */
	private static volatile boolean cachedMyriadEnabled = true;

	/** 检查万象创世蜜蜂功能是否启用（配置未加载时默认启用，向后兼容） */
	public static boolean isMyriadCreationsEnabled() {
		// 单次 volatile 读；玩法配置加载和重载时同步，不依赖机器配置的加载顺序。
		return cachedMyriadEnabled;
	}

	/**
	 * 同步万象创世启用状态；只读取归属的玩法规格，避免等待无关机器规格。
	 */
	public static void invalidateEnabledCache() {
		if (!ModConfig.GAMEPLAY_SERVER_SPEC.isLoaded()) {
			cachedMyriadEnabled = true;
		} else {
			cachedMyriadEnabled = ModConfig.SERVER.myriadCreationsEnabled.get();
		}
	}

	/** 在游戏线程发布本次配置快照的启用状态。 */
	public static void publishEnabled(boolean enabled) {
		cachedMyriadEnabled = enabled;
	}

	/** 检查是否为万象创世蜜蜂类型 */
	public static boolean isMyriadCreationsBeeType(ResourceLocation beeType) {
		return beeType != null && PBConstants.MYRIADCREATIONS_TYPE.equals(beeType);
	}

	/** 身份识别不受配置影响；只对完整万象蜂种 ID 停止行为。 */
	public static boolean isMyriadCreationsDisabled(ResourceLocation beeType) {
		return isMyriadCreationsBeeType(beeType) && !isMyriadCreationsEnabled();
	}

	/** 检查是否为万象创世蜜脾 */
	public static boolean isMyriadCreationsHoneycomb(ItemStack stack) {
		if (stack == null || stack.isEmpty()) return false;
		try {
			if (stack.getItem() == com.ayoshiko.productivebeesgenesis.util.PbCombItemRefs.honeycomb()) {
				ResourceLocation beeType = PbDataComponents.getBeeType(stack);
				return isMyriadCreationsBeeType(beeType);
			}
		} catch (Exception e) {
			final Exception cause = e;
			typeCheckThrottle.tryLogMs(System.currentTimeMillis(), suppressed -> {
				ProductiveBeesGenesis.LOGGER.warn("检查蜜脾类型时发生错误"
						+ (suppressed > 0 ? " (抑制 " + suppressed + " 次)" : ""), cause);
			});
		}
		return false;
	}

	/** 检查是否为万象创世蜜脾块 */
	public static boolean isMyriadCreationsCombBlock(ItemStack stack) {
		if (stack == null || stack.isEmpty()) return false;
		try {
			if (stack.getItem() == com.ayoshiko.productivebeesgenesis.util.PbCombItemRefs.combBlock()) {
				ResourceLocation beeType = PbDataComponents.getBeeType(stack);
				return isMyriadCreationsBeeType(beeType);
			}
		} catch (Exception e) {
			final Exception cause = e;
			typeCheckThrottle.tryLogMs(System.currentTimeMillis(), suppressed -> {
				ProductiveBeesGenesis.LOGGER.warn("检查蜜脾块类型时发生错误"
						+ (suppressed > 0 ? " (抑制 " + suppressed + " 次)" : ""), cause);
			});
		}
		return false;
	}

	/** 检查是否为任意可配置蜜脾 */
	public static boolean isConfigurableHoneycomb(ItemStack stack) {
		if (stack == null || stack.isEmpty()) return false;
		return stack.getItem() == ModItems.CONFIGURABLE_HONEYCOMB.get();
	}

	/** 检查是否为任意可配置蜜脾块 */
	public static boolean isConfigurableCombBlock(ItemStack stack) {
		if (stack == null || stack.isEmpty()) return false;
		return stack.getItem() == ModItems.CONFIGURABLE_COMB_BLOCK.get();
	}

	/** 判断两个物品是否为相同的 bee_type */
	public static boolean isSameBeeType(ItemStack a, ItemStack b) {
		if (a == null || b == null) return false;
		if (a.isEmpty() || b.isEmpty()) return false;
		ResourceLocation typeA = getBeeTypeFromStack(a);
		ResourceLocation typeB = getBeeTypeFromStack(b);
		return typeA != null && typeA.equals(typeB);
	}

	/** 从可配置蜜脾/蜜脾块中提取 bee_type */
	private static ResourceLocation getBeeTypeFromStack(ItemStack stack) {
		if (stack.isEmpty()) return null;
		if (isConfigurableHoneycomb(stack) || isConfigurableCombBlock(stack)) {
			return PbDataComponents.getBeeType(stack);
		}
		return null;
	}

	// ========== 离心机公共逻辑（供Mixin调用）==========

	/** 空转拦截统一检查方法 */
	public static boolean shouldBlockOperation(IItemHandlerModifiable handler) {
		if (!isMyriadCreationsEnabled()
				&& isMyriadCreationsItem(handler.getStackInSlot(InventoryHandlerHelper.INPUT_SLOT))) {
			return true;
		}
		return CombBlockCheckCache.checkBlockOperation(handler, MyriadCreationsEventHandler::isConfigurableItem,
			BLOCK_CHECK_CACHES);
	}

	/** 判断物品是否为可配置蜜脾或蜜脾块（用于空转拦截） */
	private static boolean isConfigurableItem(Item item) {
		return item == ModItems.CONFIGURABLE_HONEYCOMB.get()
				|| item == ModItems.CONFIGURABLE_COMB_BLOCK.get();
	}

	/** 离心机追加随机蜜脾产出（万象核心机制：转化） */
	public static boolean appendRandomCombs(
		ItemStack input,
		IItemHandlerModifiable invHandler,
		RandomSource random,
		int productivityModifier,
		List<ItemStack> reservedOutputs
	) {
		if (!isMyriadCreationsEnabled()) return !isMyriadCreationsItem(input);
		MyriadBeeTypeCache.BeeTypeCacheSnapshot snapshot = MyriadBeeTypeCache.snapshot();
		return appendRandomCombsInternal(
				input, invHandler, random, productivityModifier,
				MyriadCreationsEventHandler::isMyriadCreationsHoneycomb,
				MyriadCreationsEventHandler::isMyriadCreationsCombBlock,
				snapshot, reservedOutputs);
	}

	/** 从蜜蜂缓存中随机选取指定数量的不同类型 */
	public static List<ResourceLocation> selectDistinctBeeTypes(int count, RandomSource random) {
		if (!isMyriadCreationsEnabled()) return List.of();
		return RandomHoneycombSelector.selectDistinctBeeTypes(count, random, MyriadBeeTypeCache.cachedBeeTypes());
	}

	/** 带缓存的随机类型选择（Task 23） */
	public static List<ResourceLocation> selectDistinctBeeTypesCached(int count, Level level) {
		if (!isMyriadCreationsEnabled()) return List.of();
		return MyriadSelectionCache.selectDistinctBeeTypesCached(count, level, MyriadBeeTypeCache.cachedBeeTypes());
	}

	public static List<ResourceLocation> selectDistinctBeeTypesCached(int count, Level level, boolean blocks) {
		if (!isMyriadCreationsEnabled()) return List.of();
		return MyriadSelectionCache.selectDistinctBeeTypesCached(count, level, MyriadBeeTypeCache.cachedBeeTypes(blocks));
	}

	/** 将 total 均匀分配到各蜜蜂类型上 */
	public static Map<ResourceLocation, Integer> allocateEvenly(int total, List<ResourceLocation> types) {
		return RandomHoneycombSelector.allocateEvenly(total, types);
	}

	/** 将 total 随机分配到各蜜蜂类型上（允许某些类型为0） */
	public static Map<ResourceLocation, Integer> allocateRandomly(
		int total,
		List<ResourceLocation> types,
		RandomSource random
	) {
		return RandomHoneycombSelector.allocateRandomly(total, types, random);
	}

	/** 检查离心机输出槽是否有剩余空间 */
	public static boolean hasOutputSpace(IItemHandlerModifiable invHandler) {
		return CombBlockCheckCache.hasOutputSpace(invHandler);
	}
}
