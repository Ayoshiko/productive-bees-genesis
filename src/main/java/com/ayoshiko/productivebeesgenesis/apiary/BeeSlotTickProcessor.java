package com.ayoshiko.productivebeesgenesis.apiary;

import com.ayoshiko.productivebeesgenesis.MyriadCreationsEventHandler;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerLifecycle;
import com.ayoshiko.productivebeesgenesis.config.BalanceConfig;
import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.resource.PbResourceCatalog;
import com.ayoshiko.productivebeesgenesis.resource.ResourceRuntime;
import net.minecraft.server.level.ServerLevel;
import com.ayoshiko.productivebeesgenesis.util.BeeConversionQueries;
import com.ayoshiko.productivebeesgenesis.util.MultiFlowerBeeAdapter;
import com.ayoshiko.productivebeesgenesis.util.PBConstants;
import com.ayoshiko.productivebeesgenesis.util.SaturatingMath;
import cy.jdkdigital.productivelib.common.recipe.TagOutputRecipe.ChancedOutput;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
	 * 蜜蜂槽位 tick 处理器 — 从 {@link ApiaryTickHandler} 拆分，负责蜜蜂槽位的服务端 tick 处理逻辑。
	 * <br/>
	 * 职责：遍历蜜蜂槽推进生产计时、累积产出按 EntityType 分组批量刷新（Task 16）、
	 * 统一提取能量（v9-P3 try-finally）、配置缓存（每 100 tick 刷新）。
	 * <p>
	 * 由 {@link ApiaryTickHandler} 在每服务端 tick 委托调用，蜂笼输入由 {@link CageTickProcessor}
	 * 在本处理器之前执行，确保蜜蜂从蜂笼转移到蜂槽后再推进生产逻辑。
	 * <p>
	 * 线程安全：方块实体在服务端单线程执行，AtomicInteger 提供防御性原子计数。
	 *
	 * @since 1.0.0
	 */
class BeeSlotTickProcessor {

	/**
	 * 批量产出刷新间隔（tick）
	 * <br/>
	 * 每 10 tick（0.5秒）刷新一次累积的产出，将多次小产出合并为一次批量处理，
	 * 显著降低高频场景下的容器操作与状态切换开销。
	 * Task 3: 从 20 tick（1秒）降至 10 tick（0.5秒），降低非加速下产出→弹出的感知延迟。
	 */
	private static final int BATCH_FLUSH_INTERVAL = 10;

	/**
	 * 累积产出提前刷新阈值的判定已移至 {@link ApiaryFlushPolicy}。
	 * <br/>
	 * 基础阈值 {@link ApiaryFlushPolicy#BASE_ACCUMULATION_THRESHOLD} 按本刻批量倍率放大：
	 * Spark 分析显示满升级场景 MSPT max=54.6ms，主因是每 10 tick 一次的批量 flush
	 * 瞬间处理数百次累积产出，故用累积量提前触发把大批量拆小；但 CREATIVE 升级下
	 * 单只蜜蜂单刻即累积 tickMultiplier 次产出，固定阈值会让提前 flush 每刻触发，
	 * 反而把 flush 的固定开销放大 10 倍。
	 */

	/** 所属方块实体引用 */
	private final TileEntityMekApiary tile;

	/** 槽位管理器引用 */
	private final ApiarySlotManager slotManager;

	/** 产出处理器引用 */
	private final BeeProduceProcessor produceProcessor;

	/** 升级处理器引用 */
	private final ApiaryUpgradeHandler upgradeHandler;

	/** 喂食器管理器引用 — 花朵检查 */
	private final FeederSlotManager feederManager;

	/** 转化处理器引用 — 物品转化与方块转化（均以饲养板 BlockItem 为转化目标） */
	private final ApiaryConversionProcessor conversionProcessor;
	private long conversionBatch;

	/** O(1) 激活状态计数器 — 封装每槽位 CAS 守卫与 workingCount 增量维护 */
	private final ApiaryBeeActivationCounter activationCounter;

	/** 配置缓存 — basic 配置值（每 100 tick 刷新一次） */
	private final ApiaryConfigCache configCache;

	/**
	 * 累积产出计数器（Task 16.2）
	 * <br/>
	 * 统计自上次批量刷新以来累积的产出次数（所有蜜蜂合计）。
	 * 使用 AtomicInteger 提供防御性原子计数，便于跨线程状态查询。
	 */
	private final AtomicInteger accumulatedProgress = new AtomicInteger(0);

	/** 自上次批量刷新以来的 tick 计数（仅服务端 tick 线程访问） */
	private int tickCounter = 0;

	/** 当前 tick 的批量倍率（Tick 加速检测器设置，默认 1 表示无加速） — 由 ApiaryTickHandler 在 tick 入口设置，使用后自动重置 */
	private int tickMultiplier = 1;

	/** 每批蜜蜂遍历的起点，避免能量紧张时固定由前部槽位占满预算。 */
	private int beeSlotRotationIndex = 0;

	/**
	 * 每只蜜蜂累积的待产出次数（Task 16.2）
	 * <br/>
	 * 索引与 {@link ApiarySlotManager#getBeeSlots()} 数组一一对应。
	 * 仅服务端 tick 线程读写，无需同步。
	 * 在构造时按蜜蜂槽位数初始化，避免运行时扩容。
	 */
	private final int[] pendingProductions;

	/**
	 * 每只蜜蜂上次解析 beeData 的引用（用于 BeeTypeKey 缓存）。
	 * <br/>
	 * {@link BeeSlot#setBeeData} 在 NBT 实质变化时才会更新引用，因此引用相等可作为缓存命中依据。
	 */
	private final CompoundTag[] lastCheckedBeeData;

	/**
	 * 每只蜜蜂缓存的 BeeTypeKey（避免每 tick 重复解析 NBT 字符串）。
	 */
	private final ResourceLocation[] cachedBeeTypeKeys;

	/** 每只蜜蜂缓存的行为与天气耐受基因，仅在 beeData 引用变化后重新解析。 */
	private final BeeWorkConditionEvaluator.WorkTraits[] cachedBeeWorkTraits;

	/**
	 * 主循环预算的蜜蜂类型键数组 — 供 flushPendingProductions 复用，避免重复调用 resolveBeeTypeKeyForSlot。
	 * <br/>
	 * 在 {@link #tick()} 主循环中每只非空蜜蜂写入一次（与 {@link #cachedBeeTypeKeys} 同步更新），
	 * {@link #flushPendingProductions} 直接读取本数组，跳过 resolveBeeTypeKeyForSlot 的二次调用。
	 * 仅服务端 tick 线程访问，无需同步。
	 */
	private final ResourceLocation[] beeTypeKeyBySlot;

	/** Reused eligibility snapshot for fair partial-batch energy allocation. */
	private final boolean[] runnableBeeSlots;
    private final boolean[] preparationFailed;
    private final ApiaryFailureLog[] liveFailures;
    private final ApiaryFailureLog[] paidFailures;
    private final ApiaryFailureLog[] retainedFailures;
    private ApiaryFailureLog localRecoveryFailure;
    private ApiaryFailureLog flushFailure;
	private final PbResourceCatalog.Spec[] resourceSpecs;
	private final ApiaryResourceProduction.Prepared[] resourcePrepared;
	private final boolean[] resourcePreparationEligible;

	/** Reusable open-addressed groups for pending production slots. */
	private final PendingProductionGroup[] pendingProductionGroups;
    private static final int RETAINED_GROUPS_PER_FLUSH = 8;
    private final OrderedSlotIndex retainedGroupIndices = new OrderedSlotIndex();
    private int retainedRotationIndex;
	private final int[] pendingProductionGroupTable;
	private int activePendingProductionGroupCount;

	/**
	 * 构造蜜蜂槽位 tick 处理器
	 *
	 * @param tile              所属方块实体
	 * @param slotManager       槽位管理器
	 * @param produceProcessor  产出处理器
	 * @param upgradeHandler    升级处理器
	 * @param feederManager     喂食器管理器（花朵检查）
	 * @param activationCounter 激活状态计数器（与 {@link ApiaryTickHandler} 共享同一实例）
	 * @param conversionProcessor 转化处理器（饲养板 BlockItem 物品/方块转化）
	 */
	BeeSlotTickProcessor(TileEntityMekApiary tile, ApiarySlotManager slotManager,
			BeeProduceProcessor produceProcessor, ApiaryUpgradeHandler upgradeHandler,
			FeederSlotManager feederManager, ApiaryBeeActivationCounter activationCounter,
			ApiaryConversionProcessor conversionProcessor) {
		this.tile = tile;
		this.slotManager = slotManager;
		this.produceProcessor = produceProcessor;
		this.upgradeHandler = upgradeHandler;
		this.feederManager = feederManager;
		this.activationCounter = activationCounter;
		this.configCache = ApiaryConfigCache.create();
		this.conversionProcessor = conversionProcessor;
		this.pendingProductions = produceProcessor.production.counts;
		this.lastCheckedBeeData = new CompoundTag[slotManager.getBeeSlotCount()];
		this.cachedBeeTypeKeys = new ResourceLocation[slotManager.getBeeSlotCount()];
		this.cachedBeeWorkTraits = new BeeWorkConditionEvaluator.WorkTraits[slotManager.getBeeSlotCount()];
		this.beeTypeKeyBySlot = new ResourceLocation[slotManager.getBeeSlotCount()];
		this.runnableBeeSlots = new boolean[slotManager.getBeeSlotCount()];
        this.preparationFailed = new boolean[slotManager.getBeeSlotCount()];
        this.liveFailures = new ApiaryFailureLog[slotManager.getBeeSlotCount()];
        this.paidFailures = new ApiaryFailureLog[slotManager.getBeeSlotCount()];
        this.retainedFailures = new ApiaryFailureLog[ApiaryRetainedCycles.MAX_GROUPS];
		this.resourceSpecs = new PbResourceCatalog.Spec[slotManager.getBeeSlotCount()];
		this.resourcePrepared = new ApiaryResourceProduction.Prepared[slotManager.getBeeSlotCount()];
		this.resourcePreparationEligible = new boolean[slotManager.getBeeSlotCount()];
		this.pendingProductionGroups = new PendingProductionGroup[slotManager.getBeeSlotCount()];
        retainedGroupIndices.reset(ApiaryRetainedCycles.MAX_GROUPS);
		for (int i = 0; i < pendingProductionGroups.length; i++) {
			pendingProductionGroups[i] = new PendingProductionGroup();
		}
		int tableSize = 1;
		while (tableSize < Math.max(2, pendingProductionGroups.length * 2)) tableSize <<= 1;
		this.pendingProductionGroupTable = new int[tableSize];
	}

	/**
	 * 设置本 tick 的批量倍率（由 ApiaryTickHandler 在 tick 入口设置）。
	 * <br/>
	 * 加速模组场景下使用上一 gameTick 的最终 multiplier 作为本 gameTick 的批量倍率，
	 * 在产出次数累积时乘以此倍率，实现 N 倍产出跳过 N-1 次重复 tick 处理。
	 *
	 * @param multiplier 加速倍率，范围 [1, 1024]
	 */
	void setTickMultiplier(int multiplier) {
		this.tickMultiplier = Math.max(1, multiplier);
	}

	/**
	 * 遍历蜜蜂槽处理生产逻辑（Task 16 优化版）
	 * <br/>
	 * 流程：红石检查 → 计算批量刷新周期 → 遍历 BeeSlot（空槽跳过/花朵/输出/能量检查/推进计时/完成累积/设置状态）
	 * → 批量刷新周期到达时按 EntityType 分组批量产出 → 统一提取能量。
	 * <p>
	 * 累积补偿原理：高速度升级下 adjustedMinTicks 可能为 1，直接产出会导致每 tick N 次 insert 调用。
	 * 改为累积 20 tick 后批量处理，将 20×N 次插入合并为按物品种类数的少量插入。
	 * <p>
	 * v9-P3 修复：try-finally 确保循环中途异常时已累积的能量仍被扣除，
	 * 避免 ticksInHive 已推进、pendingEnergyCost 已累积但能量未扣除的不一致状态。
	 */
	void tick() {
		// Task 6：读取批量倍率（由 ApiaryTickHandler 设置），读取后立即重置字段
		// 使用局部变量避免循环内多次读取字段，且保证即使 tick 中途 return 字段也已重置
		int tickMultiplier = this.tickMultiplier;
		this.tickMultiplier = 1;

		// 红石检查 — 关闭时所有蜜蜂失活（CAS 守卫保证幂等，已失活槽位为 no-op）
		if (!tile.canFunction()) {
			activationCounter.deactivateAll();
			return;
		}

		// 驱动 ApiaryUpgradeCache 100-tick 自动刷新（基于内部计数器，JDTE 适配）
		// 必须在首次调用 upgradeHandler.getXxx() 之前执行，确保缓存守卫正确递增
		upgradeHandler.tickRefresh();
		Level level = slotManager.getLevel();
		if (level instanceof ServerLevel serverLevel && ResourceRuntime.reloadInProgress(serverLevel.getServer())) {
			for (BeeSlot slot : slotManager.getBeeSlots()) {
				if (!slot.isEmpty()) slot.setState(BeeState.WAITING_RELOAD);
			}
			activationCounter.deactivateAll();
			return;
		}

		// 预加载转化配方索引（幂等，仅首次全量遍历）— 供花朵有效性判定中的转化原料检查使用
		BeeConversionQueries.ensureLoaded(level);

		var energyContainer = tile.accessor().productivebeesgenesis$getEnergyContainer();
		// 防御性 null 检查 — 极少数情况下（如方块实体早期构造期或测试环境）energyContainer 可能为 null
		// 此时直接失活所有蜜蜂并返回，避免 NPE 中断 tick 处理
		if (energyContainer == null) {
			activationCounter.deactivateAll();
			return;
		}
		float timeMultiplier = upgradeHandler.getTimeMultiplier();
		// CREATIVE 升级状态循环外读取一次（Spark 优化：原在 advance 内每 tick 每蜜蜂查询，
		// 每次触发 ApiaryUpgradeCache 的 AtomicLong 自增；49 槽创造工厂每秒 980 次冗余原子操作）
		boolean hasCreativeUpgrade = upgradeHandler.hasCreativeUpgrade();
		// MachineEnergyContainer 已按 Mekanism 官方公式实时应用速度/能量升级，
		// 直接读取可同时保留普通蜂箱配置和各工厂等级的基础能耗。
		long beeEnergyCost = ApiaryEnergyMath.calculateBeeEnergyCost(
				energyContainer.getEnergyPerTick(), hasCreativeUpgrade);
		// Task 1.2：STACK 升级产出次数倍率 — 循环外计算一次，所有蜜蜂共享
		int stackProductionCount = upgradeHandler.getStackProductionCount();

		// 批量刷新周期判断 — 累积量阈值提前触发，避免满升级时单次 flush 量过大导致 MSPT 尖刺。
		// 阈值随本刻批量倍率放大（见 ApiaryFlushPolicy）：CREATIVE 升级下单只蜜蜂单刻就累积
		// tickMultiplier 次产出，固定 64 阈值会让提前 flush 每刻触发，把 flush 固定开销 ×10。
		tickCounter++;
		boolean shouldFlush = ApiaryFlushPolicy.shouldFlush(tickCounter, BATCH_FLUSH_INTERVAL,
				accumulatedProgress.get(), tickMultiplier);
		if (shouldFlush) { tickCounter = 0; conversionBatch++; }

		BeeSlot[] beeSlots = slotManager.getBeeSlots();

		// 刷新配置缓存（每 100 tick 一次，与离心机热路径配置读取一致）
		if (level != null) {
			configCache.refresh(level.getGameTime());
		}

		// 缓存输出空间状态 — 避免循环内重复调用 isOutputFull()（O(N×M) → O(N+M)）
		// 输出槽对所有蜜蜂共享，状态在一次 tick 内一致
		// 设计语义：输出满阻塞蜜蜂是虚拟缓冲区防溢出的核心 — 高倍加速混养场景下
		// 若蜜蜂持续产出，多蜂种产物会溢出输出格与缓冲区造成丢失（用户反馈的"无限产物"感知
		// 正是缓冲区积压消退过程）。产出直连（transferProducedStacks）从源头减少蜜脾占用输出槽，
		// 降低触发本阻塞的概率，而非移除阻塞本身。
		boolean outputFull = slotManager.isOutputFull();
		// Commit any fluid suffix from the previous batch before advancing bee progress.
		// Keeping production blocked while it remains pending prevents an unbounded long buffer.
		boolean pendingFluidBlocked = !produceProcessor.flushPendingFluid();
        ApiaryProductionState production = produceProcessor.production;
        ApiaryBatchUpgradeSnapshot batchUpgrades = ApiaryBatchUpgradeSnapshot.capture(tile, upgradeHandler);
        try {
            if (production.recoverLocal(beeSlots, level.registryAccess())) {
                ApiaryFailureLog.recovered(tile.getBlockPos(), localRecoveryFailure);
                localRecoveryFailure = null;
            }
        } catch (RuntimeException | LinkageError error) {
            localRecoveryFailure = ApiaryFailureLog.record(tile.getBlockPos(), localRecoveryFailure, production.request(), "local-recovery", -1, error);
        }
        production.detachReplaced(beeSlots);
        BeeState sharedBlockingState = null;
        if (production.hasInvalidData()) {
            sharedBlockingState = BeeState.PRODUCTION_SUSPENDED;
        } else if (OutputCustody.of(tile).localOutputBlocked()) {
            sharedBlockingState = BeeState.OUTPUT_SUSPENDED;
        } else if (production.hasFrozen() && !produceProcessor.flushFrozen(batchUpgrades)) {
            sharedBlockingState = produceProcessor.frozenRoutingFailed()
                    ? BeeState.OUTPUT_PREPARATION_FAILED : BeeState.WAITING_FROZEN_OUTPUT;
        } else if (tile.getOutputBuffer().hasInvalidData()) {
            sharedBlockingState = BeeState.OUTPUT_DATA_INVALID;
        } else if (tile.getOutputBuffer().productionBlocked()) {
            sharedBlockingState = BeeState.WAITING_OUTPUT_BUFFER;
        }
        boolean productionBlocked = sharedBlockingState != null;
        accumulatedProgress.set(production.total());

		// 花朵有效性缓存：使用 BeeSlot 内部 volatile 字段直接缓存 — 比 per-tick HashMap 更便宜：
		//   - cache hit: 2 次 volatile 读（cachedFlowerValidTick、cachedFlowerValid）≈ 10ns
		//   - cache miss: 1 次 LinkedHashMap.get + 2 次 volatile 写
		// currentTick 供进度推进使用；花朵判定按喂食槽语义版本跨 tick 复用。
		long currentTick = (level != null) ? level.getGameTime() : 0L;
		int flowerCacheVersion = feederManager.getFlowerCacheVersion();
		boolean checkBeeGenes = level != null && BalanceConfig.apiaryBeeGenesAffectWork();
		boolean fixedTime = checkBeeGenes && level.dimensionType().hasFixedTime();
		boolean night = checkBeeGenes && level.isNight();
		boolean raining = checkBeeGenes && level.isRaining();
		boolean thundering = checkBeeGenes && level.isThundering();
		Arrays.fill(runnableBeeSlots, false);
		Arrays.fill(resourceSpecs, null);
		var resourceCatalog = level instanceof ServerLevel serverLevel ? ResourceRuntime.pbCatalog(serverLevel) : null;
		boolean resourceReloadBlocked = level instanceof ServerLevel serverLevel
				&& ResourceRuntime.reloadBlocked(serverLevel.getServer());
		int runnableBeeCount = 0;
		int slotStart = beeSlots.length == 0 ? 0 : Math.floorMod(beeSlotRotationIndex, beeSlots.length);
		for (int slotOffset = 0; slotOffset < beeSlots.length; slotOffset++) {
			int i = (slotStart + slotOffset) % beeSlots.length;
			BeeSlot slot = beeSlots[i];
			if (slot.isEmpty()) {
				clearBeeDataCache(i);
				activationCounter.onBeeDeactivated(i);
				continue;
			}

            if (liveFailures[i] != null && liveFailures[i].source() != slot.getBeeData()) liveFailures[i] = null;
			try {
			ResourceLocation beeTypeKey = resolveBeeTypeKeyForSlot(slot, i);
			beeTypeKeyBySlot[i] = beeTypeKey;
			if (beeTypeKey == null) {
				slot.setState(BeeState.WAITING_FLOWER);
				activationCounter.onBeeDeactivated(i);
				continue;
			}
			if (BeeDesignerLifecycle.deleted(beeTypeKey)) {
				slot.setState(BeeState.RETIRED_BEE);
				activationCounter.onBeeDeactivated(i);
				continue;
			}
			if (MyriadCreationsEventHandler.isMyriadCreationsDisabled(beeTypeKey)) {
				slot.setState(BeeState.MYRIAD_DISABLED);
				activationCounter.onBeeDeactivated(i);
				continue;
			}
			if (checkBeeGenes) {
				BeeState blockingState = BeeWorkConditionEvaluator.blockingState(
						resolveBeeWorkTraitsForSlot(slot, i),
						fixedTime, night, raining, thundering);
				if (blockingState != null) {
					slot.setState(blockingState);
					activationCounter.onBeeDeactivated(i);
					continue;
				}
			}
			if (!ApiaryFlowerValidation.check(slot, beeTypeKey, flowerCacheVersion, feederManager)) {
				slot.setState(BeeState.WAITING_FLOWER);
				activationCounter.onBeeDeactivated(i);
				continue;
			}
			var resourceSpec = resourceCatalog == null ? null : resourceCatalog.get(beeTypeKey);
			resourceSpecs[i] = resourceSpec;
			if (resourceSpec == null || resourceReloadBlocked) {
				resourcePrepared[i] = null;
				resourcePreparationEligible[i] = false;
			} else {
				resourcePrepared[i] = ApiaryResourceProduction.prepare(tile, resourceSpec, upgradeHandler, slot, i,
						beeTypeKey, resourcePrepared[i], resourcePreparationEligible, i, batchUpgrades, flowerCacheVersion);
			}
			boolean resourceBlocked = resourceSpec != null && (resourceReloadBlocked || !resourcePreparationEligible[i]);
			BeeState blockingState = sharedBlockingState;
			if (blockingState == null && production.slotSuspended(i)) {
                blockingState = BeeState.PRODUCTION_SUSPENDED;
            }
            if (blockingState == null && preparationFailed[i] && pendingProductions[i] > 0) {
                blockingState = BeeState.PREPARATION_FAILED;
            }
            if (blockingState == null && !production.canAdvance(i, slot)) {
				blockingState = BeeState.WAITING_PREVIOUS_BEE;
			}
			if (blockingState == null && resourceBlocked) {
				if (resourceReloadBlocked) {
					blockingState = BeeState.WAITING_RESOURCE_RELOAD;
				} else if (!resourceSpec.validForMechanical()) {
					blockingState = BeeState.WAITING_RESOURCE_RECIPE;
				} else {
					blockingState = slot.getState();
				}
			}
			if (blockingState == null && resourceSpec == null) {
				if (pendingFluidBlocked) {
					blockingState = produceProcessor.frozenRoutingFailed()
                            ? BeeState.OUTPUT_PREPARATION_FAILED : BeeState.WAITING_FLUID;
				} else if (outputFull) {
					blockingState = BeeState.WAITING_OUTPUT;
				}
			}
			if (blockingState != null) {
				slot.setState(blockingState);
				activationCounter.onBeeDeactivated(i);
				continue;
			}
			runnableBeeSlots[i] = true;
			runnableBeeCount++;
            if (liveFailures[i] != null && liveFailures[i].phase().equals("preparation")) {
                ApiaryFailureLog.recovered(tile.getBlockPos(), liveFailures[i]);
                liveFailures[i] = null;
            }
            } catch (RuntimeException | LinkageError error) {
                liveFailures[i] = ApiaryFailureLog.record(tile.getBlockPos(), liveFailures[i], slot.getBeeData(), "preparation", i, error);
                slot.setState(BeeState.PREPARATION_FAILED);
                activationCounter.onBeeDeactivated(i);
            }
		}

		ApiaryEnergyMath.BeeTickAllocation energyAllocation = ApiaryEnergyMath.allocateBeeTicks(
				energyContainer.getEnergy(), beeEnergyCost, runnableBeeCount, tickMultiplier);
		int extraTickBeesRemaining = energyAllocation.beesWithExtraTick();
		long pendingEnergyCost = 0L;

		// v9-P3 修复：try-finally 确保循环中途异常时已累积的能量仍被扣除，
		// 避免 ticksInHive 已推进、pendingEnergyCost 已累积但能量未扣除的不一致状态
		try {
		for (int slotOffset = 0; slotOffset < beeSlots.length; slotOffset++) {
			int i = (slotStart + slotOffset) % beeSlots.length;
			BeeSlot slot = beeSlots[i];
			if (!runnableBeeSlots[i]) {
				continue;
			}

			int allocatedTicks = energyAllocation.ticksPerBee();
			if (extraTickBeesRemaining > 0) {
				allocatedTicks++;
				extraTickBeesRemaining--;
			}
			if (resourceSpecs[i] != null && level instanceof ServerLevel serverLevel) {
				var state = ApiaryResourceProduction.advance(tile, serverLevel, slot, i, beeTypeKeyBySlot[i],
						resourceCatalog, resourceSpecs[i], allocatedTicks, timeMultiplier, hasCreativeUpgrade,
						configCache.getProcessingTime(), upgradeHandler, energyContainer, beeEnergyCost, pendingEnergyCost, resourcePrepared[i],
						conversionProcessor, conversionBatch, batchUpgrades);
				slot.setState(state);
				if (state == BeeState.WORKING) activationCounter.onBeeActivated(i);
				else activationCounter.onBeeDeactivated(i);
				continue;
			}
			if (allocatedTicks <= 0) {
				slot.setState(BeeState.WAITING_ENERGY);
				activationCounter.onBeeDeactivated(i);
				continue;
			}

			try {
            production.prepareBeeSnapshot(i, slot);
			// 推进计时 — 委托 ApiaryProgressAdvancer（纯代码移动：计算完成周期、更新进度、累积待产出次数）
			pendingEnergyCost = SaturatingMath.saturatingAdd(pendingEnergyCost,
					ApiaryProgressAdvancer.advance(slot, i, allocatedTicks, currentTick,
					timeMultiplier, hasCreativeUpgrade, beeEnergyCost, stackProductionCount, configCache.getProcessingTime(),
					upgradeHandler, pendingProductions, accumulatedProgress));
			production.capture(i, slot);
			// 设置工作状态 — CAS 守卫仅在工作状态转换 0→1 时递增计数器
			slot.setState(BeeState.WORKING);
			activationCounter.onBeeActivated(i);
            ApiaryFailureLog.recovered(tile.getBlockPos(), liveFailures[i]);
            liveFailures[i] = null;
            } catch (RuntimeException | LinkageError error) {
                liveFailures[i] = ApiaryFailureLog.record(tile.getBlockPos(), liveFailures[i], slot.getBeeData(), "progress", i, error);
                slot.setState(BeeState.PREPARATION_FAILED);
                preparationFailed[i] = true;
                activationCounter.onBeeDeactivated(i);
            }
		}

		// 批量刷新累积产出（Task 16.1 + 16.2 核心优化）
		if (shouldFlush && accumulatedProgress.get() > 0 && !productionBlocked) {
			try {
				flushPendingProductions(beeSlots, level);
                if (production.total() == 0 && !production.hasFrozen()) {
                    ApiaryFailureLog.recovered(tile.getBlockPos(), flushFailure);
                    flushFailure = null;
                }
			} catch (Exception e) {
                flushFailure = ApiaryFailureLog.record(tile.getBlockPos(), flushFailure, production, "batch-flush", -1, e);
			} finally {
				// 即使异常，flushPendingProductions 可能已部分写入输出槽，仍需标记直连弹出
				tile.markDirectEjectDirty();
			}
		}

		} finally {
		// 统一提取能量 — 减少 IO 调用次数（v9-P3：finally 确保异常时也扣除已累积能量）
		if (pendingEnergyCost > 0) {
			energyContainer.extract(pendingEnergyCost, Action.EXECUTE, AutomationType.INTERNAL);
		}
		if (beeSlots.length > 0) {
			beeSlotRotationIndex = (slotStart + 1) % beeSlots.length;
		}
		}
	}

	/**
	 * 刷新累积产出 — 按 EntityType 分组批量处理（Task 16.1 + 16.2）
	 * <br/>
	 * 分组原理：同类型蜜蜂（相同 EntityType）共享一次配方查询结果，
	 * 避免每只蜜蜂重复查询配方缓存。组内所有蜜蜂的累积产出合并后一次性分发。
	 * <p>
	 * 流程：
	 * <ol>
	 *   <li>遍历蜜蜂槽，将 pendingProductions[i] > 0 的槽位按 EntityType 分组</li>
	 *   <li>对每个 EntityType 组：查询一次配方（缓存命中 O(1)）</li>
	 *   <li>调用 {@link BeeProduceProcessor#processBatchProduce} 批量产出</li>
	 *   <li>清空 pendingProductions 与 accumulatedProgress</li>
	 * </ol>
	 *
	 * @param beeSlots 蜜蜂槽数组
	 * @param level    世界实例（配方查询用）
	 */
	private void flushPendingProductions(BeeSlot[] beeSlots, Level level) {
		if (level == null) {
			// 世界暂不可用时保留已付周期。
			return;
		}

		// 按蜜蜂类型键（ResourceLocation）分组蜜蜂槽索引（Task 16.1）
		// 使用 beeTypeKey 而非 EntityType，确保 ConfigurableBee 按具体类型（如 productivebees:iron）分组
		// 仅服务器 tick 线程访问，无需并发容器
		// 固定容量开放寻址分组，避免每次 flush 重建 HashMap 节点和装箱槽位索引。
		// Task 5：复用主循环预算的 beeTypeKeyBySlot[i]，避免重复调用 resolveBeeTypeKeyForSlot
		resetPendingProductionGroups();
		for (int i = 0; i < beeSlots.length && i < pendingProductions.length; i++) {
            if (paidFailures[i] != null && paidFailures[i].source() != produceProcessor.production.bees[i].getBeeData()) paidFailures[i] = null;
			if (pendingProductions[i] <= 0 || produceProcessor.production.groupSuspended(i, false)) continue;
			BeeSlot slot = produceProcessor.production.bees[i];
			if (slot.isEmpty()) {
				continue;
			}
			try {
            ResourceLocation beeTypeKey = slot.getBeeTypeKey();
			if (beeTypeKey == null) {
				continue;
			}
			findPendingProductionGroup(beeTypeKey, produceProcessor.production.conversionCompleted(i, false),
                    produceProcessor.production.myriadCompleted(i, false)).slotIndices.add(i);
            if (paidFailures[i] != null && paidFailures[i].phase().equals("paid-snapshot")) {
                ApiaryFailureLog.recovered(tile.getBlockPos(), paidFailures[i]);
                paidFailures[i] = null;
            }
            } catch (RuntimeException | LinkageError error) {
                paidFailures[i] = ApiaryFailureLog.record(tile.getBlockPos(), paidFailures[i], slot.getBeeData(), "paid-snapshot", i, error);
                beeSlots[i].setState(BeeState.PREPARATION_FAILED);
                activationCounter.onBeeDeactivated(i);
            }
		}

		// 输出空间检查 — 刷新前再次检查，避免产物丢失
		if (slotManager.isOutputFull() || tile.getOutputBuffer().productionBlocked() || produceProcessor.production.hasInvalidData()) {
			// 输出已满，保留 pendingProductions 待下次刷新（不丢失累积产出）
			return;
		}

		// 机器级升级/per-tile 状态一轮采集一次，供所有蜂种分组共享。
		// 混养场景（每个蜜蜂格子一种蜜蜂）下分组数 = 槽位数，逐组查询会把
		// ApiaryUpgradeCache 的 AtomicLong 刷新计数与 PB 升级查询放大 N 倍。
		// 采集点必须在输出空间检查之后：无需 flush 时不做任何采集。
		ApiaryBatchUpgradeSnapshot upgrades = ApiaryBatchUpgradeSnapshot.capture(tile, upgradeHandler);

		ApiaryProductionState production = produceProcessor.production;
        for (int groupIndex = 0; groupIndex < activePendingProductionGroupCount; groupIndex++) {
            if (production.active() || production.hasFrozen() || production.hasInvalidData() || tile.getOutputBuffer().productionBlocked()
                    || OutputCustody.of(tile).localOutputBlocked()) break;
            PendingProductionGroup group = pendingProductionGroups[groupIndex];
            settleProductionGroup(group.typeKey, group.slotIndices, production.bees, pendingProductions,
                    false, level, upgrades);
        }
        ApiaryRetainedCycles retained = production.retained();
        if (retained != null && retained.groups() > 0) {
            int attempted = 0;
            int start = retainedRotationIndex;
            for (int offset = 0; offset < retained.counts.length && attempted < RETAINED_GROUPS_PER_FLUSH; offset++) {
                int index = (start + offset) % retained.counts.length;
                retainedRotationIndex = (index + 1) % retained.counts.length;
                if (retainedFailures[index] != null && (retained.bees[index] == null
                        || retainedFailures[index].source() != retained.bees[index].getBeeData())) retainedFailures[index] = null;
                if (retained.counts[index] <= 0 || production.groupSuspended(index, true)) {
                    continue;
                }
                if (production.active() || production.hasInvalidData() || production.hasFrozen() || tile.getOutputBuffer().productionBlocked()
                        || OutputCustody.of(tile).localOutputBlocked()) {
                    break;
                }
                attempted++;
                ResourceLocation type;
                try {
                    type = retained.bees[index].getBeeTypeKey();
                    if (type == null) {
                        continue;
                    }
                    if (retainedFailures[index] != null && retainedFailures[index].phase().equals("retained-snapshot")) {
                        ApiaryFailureLog.recovered(tile.getBlockPos(), retainedFailures[index]);
                        retainedFailures[index] = null;
                    }
                } catch (RuntimeException | LinkageError error) {
                    retainedFailures[index] = ApiaryFailureLog.record(tile.getBlockPos(), retainedFailures[index], retained.bees[index].getBeeData(),
                            "retained-snapshot", index, error);
                    continue;
                }
                retainedGroupIndices.reset(retained.counts.length);
                retainedGroupIndices.add(index);
                settleProductionGroup(type, retainedGroupIndices, retained.bees, retained.counts,
                        true, level, upgrades);
            }
        }
        accumulatedProgress.set(production.total());
        tile.setChanged();
    }

    private void settleProductionGroup(ResourceLocation type, OrderedSlotIndex indices, BeeSlot[] paidBees,
            int[] paidCounts, boolean retained, Level level, ApiaryBatchUpgradeSnapshot upgrades) {
        ApiaryProductionState production = produceProcessor.production;
        boolean started = false;
        try {
        // 尚未生成的已付周期仍属于原蜜蜂；禁用期间保留，重新启用后结清。
        if (MyriadCreationsEventHandler.isMyriadCreationsDisabled(type)) {
            return;
        }
        boolean feederDependentProduce = MultiFlowerBeeAdapter.isMultiFlowerBee(type);
        // 固定配方的周期已经付费完成，不再检查当前花源；动态产物仍需真实花源才能结清。
        if ((feederDependentProduce || PBConstants.WANNA_TYPE.equals(type)) && !feederManager.hasValidFlower(type)) {
            return;
        }
        Map<ItemStack, ChancedOutput> produceList = feederDependentProduce ? Map.of()
                : produceProcessor.getCachedProduce(type, level, feederManager);
        if (produceList.isEmpty() && !feederDependentProduce && !PBConstants.WANNA_TYPE.equals(type)
                && upgrades.geneSamplerCount() <= 0) {
            return;
        }
        if (tile.isFeederConversionEnabled() && tile.getOutputBuffer().freeGroups() < indices.size()) {
            return;
        }
        started = true;
        production.begin(indices, retained);
            if (!production.conversionCompleted(indices.get(0), retained)) {
                conversionProcessor.processGroupConversions(type, level, paidBees, indices, paidCounts);
                production.converted();
            }
            produceProcessor.processBatchProduce(paidBees, paidCounts, indices, type, produceList,
                    slotManager, feederManager, tile.getBlockPos(), level, tile.getOutputBuffer(),
                    upgrades, feederDependentProduce);
            ApiaryFailureLog[] failures = retained ? retainedFailures : paidFailures;
            for (int n = 0; n < indices.size(); n++) {
                int index = indices.get(n);
                if (!retained) preparationFailed[index] = false;
                ApiaryFailureLog.recovered(tile.getBlockPos(), failures[index]);
                failures[index] = null;
            }
        } catch (RuntimeException | LinkageError error) {
            boolean retryableConversion = started && "conversion".equals(production.phase())
                    && !conversionProcessor.groupConversionStarted();
            boolean retryable = !started || retryableConversion
                    || "generation".equals(production.phase()) || !production.active();
            ApiaryFailureLog[] failures = retained ? retainedFailures : paidFailures;
            for (int n = 0; n < indices.size(); n++) {
                int index = indices.get(n);
                failures[index] = ApiaryFailureLog.record(tile.getBlockPos(), failures[index], paidBees[index].getBeeData(),
                        retained ? "retained-group" : "paid-group", index, error);
            }
            if (retryableConversion) production.retryConversionPreparation();
            else if (started && production.active()) production.fail(failures[indices.get(0)].cause());
            BeeSlot[] live = slotManager.getBeeSlots();
            for (int n = 0; n < indices.size(); n++) {
                int index = indices.get(n);
                if (!retained) {
                    preparationFailed[index] = retryable;
                    live[index].setState(retryable ? BeeState.PREPARATION_FAILED : BeeState.PRODUCTION_SUSPENDED);
                    activationCounter.onBeeDeactivated(index);
                }
            }
        }
    }

	private void resetPendingProductionGroups() {
		Arrays.fill(pendingProductionGroupTable, 0);
		activePendingProductionGroupCount = 0;
	}

	private PendingProductionGroup findPendingProductionGroup(ResourceLocation typeKey, boolean converted, boolean myriadCompleted) {
		int hash = 31 * (31 * typeKey.hashCode() + Boolean.hashCode(converted)) + Boolean.hashCode(myriadCompleted);
		int tableMask = pendingProductionGroupTable.length - 1;
		int bucket = (hash ^ (hash >>> 16)) & tableMask;
		while (true) {
			int encodedGroup = pendingProductionGroupTable[bucket];
			if (encodedGroup == 0) {
				PendingProductionGroup group = pendingProductionGroups[activePendingProductionGroupCount];
				group.reset(typeKey, converted, myriadCompleted, pendingProductions.length);
				pendingProductionGroupTable[bucket] = ++activePendingProductionGroupCount;
				return group;
			}
			PendingProductionGroup group = pendingProductionGroups[encodedGroup - 1];
			if (group.typeKey.equals(typeKey) && group.converted == converted && group.myriadCompleted == myriadCompleted) return group;
			bucket = (bucket + 1) & tableMask;
		}
	}

	private static final class PendingProductionGroup {
		private ResourceLocation typeKey;
        private boolean converted;
        private boolean myriadCompleted;
		private final OrderedSlotIndex slotIndices = new OrderedSlotIndex();

		void reset(ResourceLocation typeKey, boolean converted, boolean myriadCompleted, int slotCount) {
			this.typeKey = typeKey;
            this.converted = converted;
            this.myriadCompleted = myriadCompleted;
			slotIndices.reset(slotCount);
		}
	}

	/**
	 * 清空所有累积产出计数（防御性清理）
	 */
	private void clearPendingProductions() {
		for (int i = 0; i < pendingProductions.length; i++) {
			pendingProductions[i] = 0;
		}
		accumulatedProgress.set(0);
	}

	/**
	 * 解析指定蜜蜂槽的类型键，使用引用相等缓存避免每 tick 重复解析 NBT 字符串。
	 * <br/>
	 * {@link BeeSlot} 仅在蜜蜂实质变化时更新 {@code beeData} 引用，因此引用相等可安全作为缓存键。
	 *
	 * @param slot  蜜蜂槽
	 * @param index 槽位索引
	 * @return 蜜蜂类型键，解析失败返回 null
	 */
	private ResourceLocation resolveBeeTypeKeyForSlot(BeeSlot slot, int index) {
		CompoundTag beeData = slot.getBeeData();
		ResourceLocation key = slot.getBeeTypeKey();
		if (beeData == lastCheckedBeeData[index] && key != null && key.equals(cachedBeeTypeKeys[index])) {
			return key;
		}
		lastCheckedBeeData[index] = beeData;
		cachedBeeTypeKeys[index] = key;
		cachedBeeWorkTraits[index] = null;
		return key;
	}

	/** 复用槽位 beeData 引用缓存，保证工作相关基因只在蜜蜂变化时解析一次。 */
	private BeeWorkConditionEvaluator.WorkTraits resolveBeeWorkTraitsForSlot(BeeSlot slot, int index) {
		CompoundTag beeData = slot.getBeeData();
		if (beeData != lastCheckedBeeData[index]) {
			resolveBeeTypeKeyForSlot(slot, index);
		}
		BeeWorkConditionEvaluator.WorkTraits traits = cachedBeeWorkTraits[index];
		if (traits == null) {
			traits = BeeWorkConditionEvaluator.readTraits(beeData);
			cachedBeeWorkTraits[index] = traits;
		}
		return traits;
	}

	/** 清空空槽的 NBT 引用缓存，避免长期保留已取出的蜜蜂数据。 */
	private void clearBeeDataCache(int index) {
		produceProcessor.production.releaseEmptyBee(index);
		resourcePrepared[index] = null;
		resourcePreparationEligible[index] = false;
        preparationFailed[index] = false;
        liveFailures[index] = null;
		lastCheckedBeeData[index] = null;
		cachedBeeTypeKeys[index] = null;
		cachedBeeWorkTraits[index] = null;
		beeTypeKeyBySlot[index] = null;
	}

}
