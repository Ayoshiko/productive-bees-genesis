package com.ayoshiko.productivebeesgenesis.apiary;

import cy.jdkdigital.productivebees.common.item.Gene;
import cy.jdkdigital.productivebees.common.item.HoneyTreat;
import mekanism.common.inventory.slot.BasicInventorySlot;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;

import java.util.Arrays;

/**
 * 基因小食自动喂食器（智能属性提升调度）
 * <br/>
 * 服务端 tick 驱动：读取独立小食输入槽中的带基因小食，解析其基因列表，
 * 再从蜜蜂槽中挑选「喂食后确实能提升属性」的蜜蜂喂食。喂食复用
 * {@link ApiaryHoneyTreatFeeder} 的实体路径（临时蜜蜂实体 + PB 原版
 * {@code HoneyTreat.interactLivingEntity}），保证基因概率、幼蜂成长、治疗行为与手持喂食一致。
 * <p>
 * <b>目标选择策略</b>（按优先级）：
 * <ol>
 *   <li><b>玩家选中槽</b>：{@link TileEntityMekApiary#getSelectedBeeSlot()} 已设置且该槽蜜蜂
 *       确有可提升属性时，只喂该槽——对应「玩家点击蜜蜂格子指定喂谁」</li>
 *   <li><b>缺口最大的蜜蜂</b>：扫描全部蜜蜂槽，喂「离小食提供的属性差距最大」的那只，
 *       即最需要这份基因的蜜蜂（例如放入产量/天气耐受/昼夜双行性小食时，
 *       会优先喂这几项最低的蜜蜂）；缺口相同时取索引更小者，保证行为可预测</li>
 *   <li><b>无可提升蜜蜂</b>：不动作、不消耗小食（避免满属性蜂箱空转吞小食）</li>
 * </ol>
 * <p>
 * <b>关键正确性约束</b>：
 * <ul>
 *   <li>「提升」按 {@link GeneAttributeRanking} 的期望度判定，而非裸 {@code getValue()}：
 *       性格（TEMPER）越低越好，方向与其他属性相反</li>
 *   <li>含 {@link GeneAttribute#TYPE} 的小食被整体拒绝：PB 原版对这类小食走
 *       {@code invalid_use} 分支，不施加任何基因，喂了纯属白扣物品</li>
 *   <li>纯度 0 的基因项不计入缺口：PB 施加概率为 {@code random(100) <= purity}，
 *       purity=0 时几乎必然失败，不应因此判定「可提升」而持续消耗</li>
 * </ul>
 * <p>
 * <b>性能</b>：{@link #FEED_INTERVAL_TICKS} 节流（默认每 5 tick 一次 = 每秒最多喂四只），
 * 避免 45 槽工厂版在 tick 加速下每 tick 创建临时蜜蜂实体造成的 CPU 尖峰；
 * 输入槽为空时提前短路，稳态零开销。
 * <p>
 * 线程安全：仅服务端 tick 线程调用；无共享可变状态（节流计数器为实例私有）。
 */
class GeneTreatAutoFeeder {

	/**
	 * 自动喂食间隔（tick）
	 * <br/>
	 * 每次喂食都要创建并加载一个临时蜜蜂实体（{@code EntityType.create} + {@code bee.load}），
	 * 单次成本远高于普通槽位扫描。5 tick（250ms）一次提升自动化响应速度；同一真实游戏刻
	 * 每台蜂箱最多执行一次，并按方块坐标错峰，避免高倍加速和大规模工厂把实体创建集中到同一刻。
	 */
	private static final int FEED_INTERVAL_TICKS = 5;
	private static final GeneAttribute[] RANKABLE_ATTRIBUTES = {
			GeneAttribute.PRODUCTIVITY,
			GeneAttribute.ENDURANCE,
			GeneAttribute.TEMPER,
			GeneAttribute.BEHAVIOR,
			GeneAttribute.WEATHER_TOLERANCE
	};

	private ApiaryFailureLog feedingFailure;

	private final TileEntityMekApiary tile;
	private final ApiarySlotManager slotManager;

	/** 上次执行喂食尝试的游戏刻（-1 表示尚未执行过） */
	private long lastFeedTick = -1L;

	/** 按方块坐标错峰，避免同一批蜂箱在同一游戏刻同时创建临时实体。 */
	private final long feedPhase;

	/** 输入栈引用未变时复用编译后的目标期望度，避免按蜜蜂重复解析基因值。 */
	private ItemStack cachedTreatReference;
	private ItemStack cachedTreatSnapshot = ItemStack.EMPTY;
	private final int[] cachedTargetScores = new int[GeneAttribute.values().length];
	private boolean cachedTreatHasType;
	private boolean cachedTreatHasTargets;

	/**
	 * 构造自动喂食器
	 *
	 * @param tile        蜂箱方块实体
	 * @param slotManager 蜜蜂槽管理器
	 */
	GeneTreatAutoFeeder(TileEntityMekApiary tile, ApiarySlotManager slotManager) {
		this.tile = tile;
		this.slotManager = slotManager;
		this.feedPhase = Math.floorMod(tile.getBlockPos().asLong(), FEED_INTERVAL_TICKS);
	}

	/**
	 * 每服务端 tick 尝试喂食一只蜜蜂（受 {@link #FEED_INTERVAL_TICKS} 节流）。
	 * <br/>
	 * 输入槽为空 / 物品非带基因小食 / 含 TYPE 基因 / 无可提升蜜蜂时不做任何操作，不消耗物品。
	 * 本方法在 {@link ApiarySlotManager#processCageInput} 之前调用，两个输入槽独立处理。
	 *
	 * @return true 表示本次成功喂食了一只蜜蜂（小食已消耗 1 个）
	 */
	boolean tryAutoFeed() {
		try {
			// 1. 便宜的短路检查放最前：输入槽空 / 非小食时不进入节流记账，稳态零开销
			BasicInventorySlot treatSlot = slotManager.getGeneTreatSlot();
			if (treatSlot == null || treatSlot.isEmpty()) return false;
			ItemStack treat = treatSlot.getStack();
			if (!ApiarySlotManager.isGeneTreat(treat)) return false;

			// 2. 节流：实体创建路径较贵，限制为每 FEED_INTERVAL_TICKS 一次
			if (!tryBeginFeedWindow()) return false;

			if (!prepareCachedTreat(treat)) return false;
			// PB 对含 TYPE 的小食走 invalid_use 分支，不施加任何基因：整体拒绝，避免白扣
			if (cachedTreatHasType) return false;

			int targetIndex = selectTarget();
			if (targetIndex < 0) return false;

			// 复用实体喂食路径，成功后从小食所在槽消耗 1 个
			boolean fed = ApiaryHoneyTreatFeeder.feedGeneTreatFromSlot(tile, targetIndex, treat, treatSlot);
			if (fed) {
				ApiaryFailureLog.recovered(tile.getBlockPos(), feedingFailure);
				feedingFailure = null;
			}
			return fed;
		} catch (Exception e) {
			feedingFailure = ApiaryFailureLog.record(tile.getBlockPos(), feedingFailure,
					tile, "gene-treat-feed", -1, e);
			return false;
		}
	}

	/**
	 * 节流窗口判定：按方块位置分配相位，每 {@link #FEED_INTERVAL_TICKS} 个游戏刻放行一次。
	 * <br/>
	 * 使用真实游戏刻而非调用计数，使 tick 加速（JDTE / 时间权杖）下的喂食速率
	 * 仍与真实时间挂钩，不会因加速倍率放大实体创建开销。
	 * 同一游戏刻最多放行一次，避免时间加速器重复调用方块 tick 时放大实体创建开销。
	 *
	 * @return true 表示本 tick 允许执行一次喂食尝试
	 */
	private boolean tryBeginFeedWindow() {
		var level = tile.getLevel();
		if (level == null) return false;
		long now = level.getGameTime();
		// 同一 gameTime 可能被时间加速器重复调用，严格限制每台蜂箱每刻最多一次。
		if (lastFeedTick == now) return false;
		// 以方块坐标错峰；游戏刻回退/换世界时仍可在新的相位重新开始。
		if (Math.floorMod(now + feedPhase, FEED_INTERVAL_TICKS) != 0L) return false;
		lastFeedTick = now;
		return true;
	}

	/**
	 * 把当前输入栈的基因列表预编译为按属性索引的目标期望度。
	 * <p>
	 * 数量消耗不会使缓存失效；组件快照用于识别自动化原地替换基因数据的少见情况。
	 * 同属性出现多次时只保留最高目标，后续扫描每只蜜蜂只做固定五次数组读取，
	 * 不再重复执行 PB gene parsing 或遍历原始 gene item NBT。
	 */
	private boolean prepareCachedTreat(ItemStack treat) {
		if (treat != cachedTreatReference || !ItemStack.isSameItemSameTags(treat, cachedTreatSnapshot)) {
			cachedTreatReference = treat;
			cachedTreatSnapshot = treat.copyWithCount(1);
			Arrays.fill(cachedTargetScores, -1);
			cachedTreatHasType = false;
			cachedTreatHasTargets = false;
			ListTag genes = HoneyTreat.getGenes(treat);
			if (genes != null) {
				for (int i = 0; i < genes.size(); i++) {
					CompoundTag geneTag = genes.getCompound(i);
					ItemStack gene = ItemStack.of(geneTag);
					GeneAttribute attribute = GeneAttribute.fromBeeAttribute(Gene.getAttribute(gene));
					if (attribute == null && !Gene.getAttributeName(gene).isEmpty()) {
						cachedTreatHasType = true;
						continue;
					}
					if (attribute == null || !GeneAttributeRanking.isRankable(attribute)) continue;
					Integer purity = geneTag.contains("purity") ? geneTag.getInt("purity") : Gene.getPurity(gene);
					if (purity == null || purity <= 0) continue;
					Integer target = Gene.getValue(gene);
					if (target == null || target < 0 || target > attribute.maxValue) continue;
					int index = attribute.ordinal();
					int score = GeneAttributeRanking.desirability(attribute, target);
					cachedTargetScores[index] = Math.max(cachedTargetScores[index], score);
					cachedTreatHasTargets = true;
				}
			}
		}
		return cachedTreatHasTargets;
	}

	/**
	 * 挑选喂食目标蜜蜂槽索引。
	 * <br/>
	 * 优先级：玩家选中槽 → 缺口最大的蜜蜂。
	 *
	 * @return 目标蜜蜂槽索引；无可提升蜜蜂返回 -1
	 */
	private int selectTarget() {
		BeeSlot[] slots = slotManager.getBeeSlots();
		int selected = tile.getSelectedBeeSlot();
		// 1. 玩家选中槽 — 只要该槽蜜蜂确有可提升属性就独占喂食权（尊重玩家显式意图）
		if (selected >= 0 && selected < slots.length && improvementGap(slots[selected]) > 0) {
			return selected;
		}
		// 2. 扫描全部蜜蜂槽，喂「缺口最大」的那只；相同缺口取索引更小者（行为可预测）
		int bestIndex = -1;
		int bestGap = 0;
		for (int i = 0; i < slots.length; i++) {
			int gap = improvementGap(slots[i]);
			if (gap > bestGap) {
				bestGap = gap;
				bestIndex = i;
			}
		}
		return bestIndex;
	}

	/**
	 * 计算该蜜蜂相对这份小食的「可提升缺口」总量。
	 * <br/>
	 * 缺口 = 所有属性上「小食期望度 − 蜜蜂当前期望度」的正值之和。
	 * 返回 0 表示这只蜜蜂在该小食覆盖的属性上已不低于小食水平，喂了没有收益。
	 * <p>
	 * 期望度由 {@link GeneAttributeRanking} 提供，已处理 TEMPER 的反向语义。
	 * 纯度 0 的基因项被跳过：PB 的施加判定为 {@code random.nextInt(100) <= purity}，
	 * purity=0 时命中概率仅 1%，不足以支撑「持续消耗小食」的判定。
	 *
	 * @param slot  候选蜜蜂槽
	 * @return 可提升缺口总量（0 表示无收益）
	 */
	private int improvementGap(BeeSlot slot) {
		if (slot == null || slot.isEmpty()) return 0;
		// PB 12 的蜂笼可装普通蜂。它们没有可提升的基因，不能抢占指定槽或最大缺口。
		CompoundTag data = slot.getBeeData();
		if (data == null) return 0;
		if (data.contains("isProductiveBee", Tag.TAG_BYTE)) {
			if (!data.getBoolean("isProductiveBee")) return 0;
		} else {
			// 旧蜂笼和直接写入的 Occupant 可能没有 PB 标记。
			EntityType<?> type = BeeNbtHelper.resolveEntityType(data);
			if (type == null || type == EntityType.BEE) return 0;
		}
		GeneSampleProfile profile = slot.getGeneSampleProfile();
		if (profile == null) return 0;

		int totalGap = 0;
		for (GeneAttribute attribute : RANKABLE_ATTRIBUTES) {
			int targetScore = cachedTargetScores[attribute.ordinal()];
			if (targetScore < 0) continue;
			int currentScore = GeneAttributeRanking.desirability(attribute, profile.value(attribute));
			if (targetScore > currentScore) {
				totalGap += targetScore - currentScore;
			}
		}
		return totalGap;
	}
}
