package com.ayoshiko.productivebeesgenesis.apiary;

import com.ayoshiko.productivebeesgenesis.mek.DevModeManager;
import com.ayoshiko.productivebeesgenesis.util.DevLog;
import com.ayoshiko.productivebeesgenesis.util.SaturatingMath;

/** 能量分配后推进单槽进度，已付周期由生产状态的槽位数组持有。 */
final class ApiaryProgressAdvancer {

	private ApiaryProgressAdvancer() {
	}

	/** 传统物品与资源分支共用同一周期长度，避免升级后进度语义分叉。 */
	static int requiredTicks(BeeSlot slot, int fallback, float multiplier, boolean creative) {
		int base = slot.getBaseMinOccupationTicks();
		if (base <= 0) base = fallback;
		float safe = SaturatingMath.positiveFiniteFloat(multiplier, 1.0f);
		return creative ? 1 : Math.max(1, SaturatingMath.saturatingRoundToInt((double) base * safe));
	}

	static long advance(BeeSlot slot, int slotIndex, int tickMultiplier, long currentTick,
			float timeMultiplier, boolean hasCreativeUpgrade, long beeEnergyCost, int stackProductionCount,
			int cachedProcessingTime, ApiaryUpgradeHandler upgradeHandler, int[] pendingProductions) {

		long acceleratedEnergyCost = ApiaryEnergyMath.calculateAcceleratedEnergyCost(beeEnergyCost, tickMultiplier);

		int currentTicks = slot.getTicksInHive();
		int adjustedMinTicks = requiredTicks(slot, cachedProcessingTime, timeMultiplier, hasCreativeUpgrade);
		if ((currentTick % 100) == 0 && DevModeManager.isEnabled()) {
			int baseMinTicks = slot.getBaseMinOccupationTicks();
			if (baseMinTicks <= 0) {
				baseMinTicks = cachedProcessingTime;
			}
			DevLog.debug("apiary_speed",
					"蜂箱速度诊断 slot={} baseMinTicks={} timeMultiplier={} "
							+ "mekTimeMul={} pbTimeDivisor={} speedUpgrades={} maxSpeed={} "
							+ "maxUpgradeMul={} adjustedMinTicks={}",
					slotIndex, baseMinTicks, timeMultiplier,
					upgradeHandler.getMekSpeedTimeMultiplier(),
					ApiaryUpgradeMath.getPbTimeDivisor(upgradeHandler),
					upgradeHandler.getMekSpeedUpgrades(),
					ApiaryUpgradeMath.getMaxSpeedUpgrades(),
					ApiaryUpgradeMath.getMaxUpgradeMultiplier(),
					adjustedMinTicks);
		}
		// 同步 adjustedMinTicks 到 BeeSlot，确保 tooltip 工作进度显示正确的工作 tick 上限
		// 修复：此前不更新 minOccupationTicks 导致 tooltip 始终显示 300/0 tick（0%）
		if (slot.getMinOccupationTicks() != adjustedMinTicks) {
			slot.setMinOccupationTicks(adjustedMinTicks);
		}
		// Tick 加速器会在同一 game tick 重复调用方块实体；后续调用被跳过时，
		// 这里一次推进对应数量的虚拟 tick。这样进度和完成节奏真实加速，
		// 不再等到周期结束后才一次性乘产出，同时总产量保持与原批处理策略一致。
		long advancedTicks = SaturatingMath.saturatingAdd(
				Math.max(0, currentTicks), Math.max(1, tickMultiplier));
		int completedCycles = (int) Math.min(Integer.MAX_VALUE,
				advancedTicks / adjustedMinTicks);
		int newTicks = (int) (advancedTicks % adjustedMinTicks);
		slot.setTicksInHive(newTicks);

		// 更新进度（供 GUI 进度条渲染）
		slot.setProgress((float) newTicks / adjustedMinTicks);

		// 完成累积 — 达到最小 occupation ticks 时累积待产出次数（不立即产出）
		if (completedCycles > 0) {
			// STACK 倍率作用于每个真实完成周期；概率产出仍由后续批量采样处理。
			int pendingCount = SaturatingMath.saturatingToInt(SaturatingMath.saturatingMultiply(
					Math.max(0, stackProductionCount), completedCycles));
			pendingProductions[slotIndex] = ApiaryEnergyMath.saturatingAdd(pendingProductions[slotIndex], pendingCount);
		}

		return acceleratedEnergyCost;
	}
}
