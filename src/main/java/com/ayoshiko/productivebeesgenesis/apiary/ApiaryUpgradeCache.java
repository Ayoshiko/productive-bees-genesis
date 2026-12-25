package com.ayoshiko.productivebeesgenesis.apiary;

import net.minecraft.core.BlockPos;

/**
 * 每个方块实体独立持有升级缓存，服务端和客户端各自只在所属线程读写。
 * 升级变更立即失效，保留按访问次数刷新的机制以适应加速调用。
 */
public class ApiaryUpgradeCache {

	/** 缓存刷新间隔（调用次数） — 对齐 BeeSlotTickProcessor.configCache 周期 */
	public static final int REFRESH_INTERVAL = 100;

	private final ApiaryUpgradeHandler handler;
	private final BlockPos position;
	private ApiaryFailureLog refreshFailure;
	private int callsUntilRefresh;
	private boolean refreshFailed;
	private float cachedTimeMultiplier;
	private float cachedEnergyMultiplier;
	private float cachedProductivityMultiplier;
	private boolean cachedHasCombBlock;
	private int cachedGeneSamplerCount;
	private boolean cachedHasCreativeUpgrade;

	/**
	 * 构造升级倍率缓存
	 *
	 * @param handler 所属升级处理器，用于调用原方法计算倍率
	 */
	public ApiaryUpgradeCache(ApiaryUpgradeHandler handler, BlockPos position) {
		this.handler = handler;
		this.position = position;
	}

	public void refreshIfNeeded() {
		if (callsUntilRefresh == 0) {
			doRefresh();
			callsUntilRefresh = REFRESH_INTERVAL;
		}
		callsUntilRefresh--;
	}

	/** 全部计算成功后再发布。若失败，读取方直接查询对应升级直至下次刷新。 */
	private void doRefresh() {
		try {
			float timeMultiplier = handler.computeTimeMultiplier();
			float energyMultiplier = handler.computeEnergyMultiplier();
			float productivityMultiplier = handler.computeProductivityMultiplier();
			boolean hasCombBlock = handler.computeHasCombBlockUpgrade();
			int geneSamplerCount = handler.computeGeneSamplerCount();
			boolean hasCreativeUpgrade = handler.computeHasCreativeUpgrade();
			cachedTimeMultiplier = timeMultiplier;
			cachedEnergyMultiplier = energyMultiplier;
			cachedProductivityMultiplier = productivityMultiplier;
			cachedHasCombBlock = hasCombBlock;
			cachedGeneSamplerCount = geneSamplerCount;
			cachedHasCreativeUpgrade = hasCreativeUpgrade;
			refreshFailed = false;
			ApiaryFailureLog.recovered(position, refreshFailure);
			refreshFailure = null;
		} catch (Exception e) {
			refreshFailed = true;
			refreshFailure = ApiaryFailureLog.record(position, refreshFailure, handler, "upgrade-cache", -1, e);
		}
	}

	/**
	 * 获取时间倍率
	 * <br/>
	 * 首次访问或距上次刷新 ≥ {@value #REFRESH_INTERVAL} 次调用时自动触发刷新。
	 * 刷新失败时退化为直接调用 {@link ApiaryUpgradeHandler#computeTimeMultiplier()}（不走缓存）。
	 *
	 * @return 时间倍率（>0，越小越快）
	 */
	public float getTimeMultiplier() {
		refreshIfNeeded();
		if (refreshFailed) {
			return handler.computeTimeMultiplier();
		}
		return cachedTimeMultiplier;
	}

	/**
	 * 获取能耗倍率
	 * <br/>
	 * 首次访问或距上次刷新 ≥ {@value #REFRESH_INTERVAL} 次调用时自动触发刷新。
	 * 刷新失败时退化为直接调用 {@link ApiaryUpgradeHandler#computeEnergyMultiplier()}（不走缓存）。
	 *
	 * @return 能耗倍率（≥1.0）
	 */
	public float getEnergyMultiplier() {
		refreshIfNeeded();
		if (refreshFailed) {
			return handler.computeEnergyMultiplier();
		}
		return cachedEnergyMultiplier;
	}

	/**
	 * 获取生产力倍率
	 * <br/>
	 * 首次访问或距上次刷新 ≥ {@value #REFRESH_INTERVAL} 次调用时自动触发刷新。
	 * 刷新失败时退化为直接调用 {@link ApiaryUpgradeHandler#computeProductivityMultiplier()}（不走缓存）。
	 *
	 * @return 生产力倍率（≥1.0）
	 */
	public float getProductivityMultiplier() {
		refreshIfNeeded();
		if (refreshFailed) {
			return handler.computeProductivityMultiplier();
		}
		return cachedProductivityMultiplier;
	}

	/**
	 * 是否安装了蜜脾块升级
	 * <br/>
	 * 首次访问或距上次刷新 ≥ {@value #REFRESH_INTERVAL} 次调用时自动触发刷新。
	 * 刷新失败时退化为直接调用 {@link ApiaryUpgradeHandler#computeHasCombBlockUpgrade()}（不走缓存）。
	 *
	 * @return true 如果已安装 BLOCK 升级或 Ω 产量升级
	 */
	public boolean hasCombBlockUpgrade() {
		refreshIfNeeded();
		if (refreshFailed) {
			return handler.computeHasCombBlockUpgrade();
		}
		return cachedHasCombBlock;
	}

	public boolean hasGeneSamplerUpgrade() {
		return getGeneSamplerCount() > 0;
	}

	/**
	 * 获取基因采样器安装数量
	 * <br/>
	 * 首次访问或距上次刷新 ≥ {@value #REFRESH_INTERVAL} 次调用时自动触发刷新。
	 * 刷新失败时退化为直接调用 {@link ApiaryUpgradeHandler#computeGeneSamplerCount()}（不走缓存）。
	 *
	 * @return 基因采样器安装数量（0 表示未安装）
	 */
	public int getGeneSamplerCount() {
		refreshIfNeeded();
		if (refreshFailed) {
			return handler.computeGeneSamplerCount();
		}
		return cachedGeneSamplerCount;
	}

	/**
	 * 是否安装了MEKExtras CREATIVE升级
	 * <br/>
	 * 首次访问或距上次刷新 ≥ {@value #REFRESH_INTERVAL} 次调用时自动触发刷新。
	 * 刷新失败时退化为直接调用 {@link ApiaryUpgradeHandler#computeHasCreativeUpgrade()}（不走缓存）。
	 *
	 * @return true 如果已安装 CREATIVE 升级
	 */
	public boolean hasCreativeUpgrade() {
		refreshIfNeeded();
		if (refreshFailed) {
			return handler.computeHasCreativeUpgrade();
		}
		return cachedHasCreativeUpgrade;
	}

	public void invalidate() {
		callsUntilRefresh = 0;
	}
}
