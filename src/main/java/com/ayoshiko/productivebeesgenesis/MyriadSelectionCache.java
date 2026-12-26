package com.ayoshiko.productivebeesgenesis;

import net.minecraft.FieldsAreNonnullByDefault;
import net.minecraft.MethodsReturnNonnullByDefault;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;

import javax.annotation.ParametersAreNonnullByDefault;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
	 * 万象创世蜜蜂类型选择缓存（Task 23 + Task 4 锁优化）
	 * <p>
	 * 从 {@link MyriadCreationsEventHandler} 抽取的类型选择缓存逻辑，遵循单一职责原则（SRP）：
	 * <ul>
	 *   <li>按 {@code (count, gameTime, beeTypesVersion)} 复用随机选择结果</li>
	 *   <li>同 tick 同 count 的多次选择合并为一次随机采样，显著降低 CPU 占用</li>
	 *   <li>缓存版本号在蜜蜂类型缓存更新或配置重载时递增，自动失效旧结果</li>
	 * </ul>
	 * <p>
	 * <b>线程安全</b>：{@code BEE_TYPES_VERSION} 使用 {@link AtomicInteger}，
	 * 每个 count 槽位通过 {@link AtomicReferenceArray} 原子发布不可变 {@link SelectionSnapshot}，
	 * 避免多字段分步写入导致的撕裂读或失效窗口返回空列表。
	 */
@ParametersAreNonnullByDefault
@FieldsAreNonnullByDefault
@MethodsReturnNonnullByDefault
public final class MyriadSelectionCache {

	/** 蜜蜂类型缓存版本号，每次成功更新 cachedBeeTypes 后递增 */
	private static final AtomicInteger BEE_TYPES_VERSION = new AtomicInteger(0);

	/** 每 count 每 tick 的类型选择缓存（工厂中 count 通常为 1–3，预留到 9 覆盖蜂箱聚合路径） */
	static final int MAX_SELECTION_CACHE = 9;
	private static final AtomicReferenceArray<SelectionSnapshot> SELECTION_CACHES =
			new AtomicReferenceArray<>(MAX_SELECTION_CACHE + 1);

	private MyriadSelectionCache() {
		// 工具类禁止实例化
	}

	/** 类型选择缓存的不可变快照，单次 volatile 读写原子发布 */
	private record SelectionSnapshot(
			long tick,
			int version,
			WeakReference<Level> level,
			List<ResourceLocation> pool,
			List<ResourceLocation> selected) {
		boolean matches(long currentTick, int currentVersion, Level currentLevel, List<ResourceLocation> currentPool) {
			return tick == currentTick
					&& version == currentVersion
					&& level.get() == currentLevel
					&& pool == currentPool;
		}
	}

	/**
	 * 蜜蜂类型缓存更新后调用 — 递增版本号使类型选择缓存自动失效。
	 * <p>
	 * 失效后下次 {@link #selectDistinctBeeTypesCached} 会重新随机采样。
	 */
	static void onBeeTypesUpdated() {
		BEE_TYPES_VERSION.incrementAndGet();
	}

	/**
	 * 失效所有类型选择缓存条目（配置重载时调用）。
	 * <p>
	 * 递增版本号并原子清空已发布快照，使后续调用重新随机采样。
	 */
	static void invalidate() {
		BEE_TYPES_VERSION.incrementAndGet();
		// 原子清空各槽位快照，强制下次 selectDistinctBeeTypesCached 重新随机采样，不修改已发布快照
		for (int i = 0; i < SELECTION_CACHES.length(); i++) {
			SELECTION_CACHES.set(i, null);
		}
	}

	/**
	 * 带缓存的随机类型选择（Task 23 + Task 4 锁优化）
	 * <p>
	 * 在工厂 256x 高倍加速、每 tick 多次完成万象创世配方的场景下，
	 * 原 {@link MyriadCreationsEventHandler#selectDistinctBeeTypes(int, RandomSource)}
	 * 会被高频调用，产生大量 {@link java.util.HashSet} 分配与随机数计算。此缓存按
	 * {@code (count, gameTime, beeTypesVersion)} 复用结果，将同 tick 同 count 的
	 * 多次选择合并为一次随机采样，显著降低 CPU 占用。
	 * <p>
	 * 随机性影响：同一游戏刻内相同 {@code count} 的多次完成使用同一类型集合；
	 * 下一游戏刻会重新随机，长期分布基本不变，且更有利于同类型堆叠。
	 * <p>
	 * 每个 count 槽位通过一次原子快照读写发布结果；并发未命中可能重复执行随机选择。
	 *
	 * @param count          需要选取的类型数
	 * @param level          世界（用于获取当前游戏刻与随机源）
	 * @param cachedBeeTypes 蜜蜂类型缓存
	 * @return 选中的蜜蜂类型列表
	 */
	static List<ResourceLocation> selectDistinctBeeTypesCached(
			int count, Level level, List<ResourceLocation> cachedBeeTypes) {
		if (count <= 0 || level == null) {
			return List.of();
		}
		int poolSize = cachedBeeTypes.size();
		if (poolSize == 0) {
			return List.of();
		}
		if (count >= poolSize) {
			return List.copyOf(cachedBeeTypes);
		}
		if (count > MAX_SELECTION_CACHE) {
			// 超出缓存范围时回退到无缓存版本（防御性）
			return RandomHoneycombSelector.selectDistinctBeeTypes(count, level.getRandom(), cachedBeeTypes);
		}

		long currentTick = level.getGameTime();
		int currentVersion = BEE_TYPES_VERSION.get();
		SelectionSnapshot snapshot = SELECTION_CACHES.get(count);
		if (snapshot != null && snapshot.matches(currentTick, currentVersion, level, cachedBeeTypes)) {
			return snapshot.selected();
		}

		// 仅计算实际请求的 count；候选池与结果均以不可变快照单次原子发布。
		List<ResourceLocation> selected = List.copyOf(
				RandomHoneycombSelector.selectDistinctBeeTypes(count, level.getRandom(), cachedBeeTypes));
		SELECTION_CACHES.set(count, new SelectionSnapshot(
				currentTick, currentVersion, new WeakReference<>(level), cachedBeeTypes, selected));
		return selected;
	}
}
