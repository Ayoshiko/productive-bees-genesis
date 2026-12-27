package com.ayoshiko.productivebeesgenesis.mek;

import com.ayoshiko.productivebeesgenesis.MyriadCreationsEventHandler;
import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.port.DataComponents;
import com.ayoshiko.productivebeesgenesis.port.ForgeNbt;
import com.ayoshiko.productivebeesgenesis.util.ForgeEnergyUnits;
import com.ayoshiko.productivebeesgenesis.util.LogThrottle;
import cy.jdkdigital.productivebees.common.recipe.CentrifugeRecipe;
import mekanism.api.inventory.IInventorySlot;
import mekanism.common.inventory.container.MekanismContainer;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fluids.FluidStack;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
	 * PB配方处理器 — 主协调器，委托子组件处理配方查找/输出聚合/万象创世/能量缓存/输出检查。
	 * 线程安全：方块实体在服务端单线程执行，无需同步锁。
	 */
public class PbRecipeProcessor {
	private static final String NBT_COMMITTED_PENDING = "productivebeesgenesis_pb_committed_pending";
	private static final String NBT_PAID_WORK = "productivebeesgenesis_pb_paid_work";

	/** 只描述当前车道的故障；资产所有权仍由原付款、输入和输出记录保存。 */
	public enum LaneState {
		READY,
		PROCESSING_FAILED,
		PAYMENT_UNCERTAIN,
		INPUT_UNCERTAIN,
		OUTPUT_UNCERTAIN,
		RESOURCE_UNCERTAIN,
		SMELTING_PENDING,
		SHARED_PAYMENT_UNCERTAIN,
		PAYMENT_PENDING
	}

	private static final LaneState[] LANE_STATES = LaneState.values();

	/** PB配方处理上下文 — 由Factory TileEntity提供 */
	private final PbRecipeContext context;

	/** 日志前缀（区分原版/ME/EME工厂） */
	private final String logPrefix;

	/** PB配方处理进度（tick） — 每进程独立，真实进度 */
	private final int[] pbOperatingTicks;

	/** Task 23: 同步缓冲数组（trackArray 监控此数组而非 pbOperatingTicks，实现节流） */
	private final int[] syncedOperatingTicks;

	/** PB配方是否正在处理 — 每进程独立 */
	private final boolean[] pbProcessing;

	/** PB配方处理总时间（tick） — 每进程独立，同步到客户端用于进度条显示 */
	private final int[] pbProcessingTime;
	private final int[] laneStates;
	private final LaneFailure[] laneFailures;
	private static final class LaneFailure {
		final String phase;
		final Throwable cause;
		final BlockPos position;
		final UUID paymentRequest;
		long repeats;
		boolean recoveryConfirmed;
		long lastSummaryNanos = System.nanoTime();

		LaneFailure(String phase, Throwable cause, BlockPos position, UUID paymentRequest) {
			this.phase = phase;
			this.cause = cause;
			this.position = position;
			this.paymentRequest = paymentRequest;
		}
	}

	/** PB离心配方缓存 — 每进程独立 */
	@Nullable
	private final CentrifugeRecipe[] cachedPbRecipes;

	/** 预留配方缓存持有完整输入组件身份；数量变化不改变配方与流体模板。 */
	private final ItemStack[] reservedPbInputs;
	/** 多流体预留阶段的配方结果，null 表示该输入已确认没有 PB 配方。 */
	@Nullable
	private final CentrifugeRecipe[] reservedPbRecipes;
	private final FluidStack[] reservedPbFluids;
	private Level reservedPbRecipeLevel;
	/** 多流体预留阶段复用的唯一流体类型缓冲，避免同流体按进程重复查映射。 */
	private final FluidStack[] reservedFluidTypes;

	/** 配方查找器（双层缓存：inputRecipeCache 指纹TTL + pbRecipeCache LRU） */
	private final PbRecipeFinder recipeFinder;

	/** 输出聚合器数组（每进程独立，批量插入减少 listener 触发次数） */
	private final PbRecipeCompleter[] recipeCompleters;
	private final boolean[] emptyFactoryProcesses;
	/** 无法可靠定位到进程的已付产物保留整个外层原文，不能让后续条目覆盖它。 */
	private Tag invalidCommittedPending;
	private Tag invalidPaidWork;
	private boolean legacyInventoryPending;
	private final PbRecipeProcessorStateHelper.PaidWork[] paidWork;
	private final PbPaidWorkCache paidWorkCache;
	private final PbFactoryOutputBatch factoryOutputBatch;
	private final boolean[] factoryPendingAttempted;
	private boolean factoryPassActive;
	private final boolean[] restoredLegacyProgress;
	private final ItemStack[] legacyInputs;
	private final PbPausedWorkBuffer pausedWork;
	private final boolean[] resumePaidCycle;

	/** 万象创世处理器（持有共享数组引用） */
	private final MyriadCreationsHandler myriadHandler;

	/** 能量与 ticks 缓存 — 时间窗口内 getTicksForBase 结果缓存 */
	private final PbRecipeEnergyCache energyCache;

	/** SMELTING配方缓存（封装每进程的输入到SMELTING配方存在性映射） */
	private final SmeltingRecipeCache smeltingCache;
	private final SmeltingWorkState smeltingWork;

	/** 上次缓存时的配方版本号 — 用于检测配方重载，volatile 保证可见性 */
	private volatile long lastRecipeVersion = -1L;

	/** 上次检查配方版本时的 gameTick — 每 gameTick 仅查询一次 RECIPE_VERSION，避免 256x 下高频 volatile 读 */
	private long lastCheckedGameTick = -1L;

	/** 缓存的每tick能量消耗（每次进入处理方法时刷新，避免循环内重复调用可能涉及Math.pow的计算） */
	private long cachedEnergyPerTick;

	/** 缓存的每tick操作数（每次进入处理方法时刷新，升级变更会在下次进入方法时自动反映） */
	private int cachedOperationsPerTick;

	/** Task 3 性能优化：每 tick 缓存的流体槽满载状态，volatile 保证可见性 */
	private volatile boolean cachedFluidTankFull = false;

	/** maxOpsPerTick 配置缓存刷新间隔（tick）— 参考 BeeSlotTickProcessor.CONFIG_REFRESH_INTERVAL */
	private static final int MAX_OPS_REFRESH_INTERVAL = 100;

	/** 缓存的 maxOpsPerTick 配置值（每 100 tick 刷新，避免每 tick 反射式 NeoForge 配置查询） */
	private volatile int cachedMaxOpsPerTick = 0;

	/** 上次刷新 maxOpsPerTick 配置缓存的游戏刻 — volatile 保证跨线程可见性 */
	private volatile long lastMaxOpsRefreshTick = 0L;


	/** Task 23: 进度同步计数器（每 tick 递增，% 5 == 0 时同步） */
	private int progressSyncCounter = 0;

	/** 当前 tick 的批量倍率（Tick 加速检测器设置,默认 1 表示无加速） — 由调用方在 tick 入口设置,使用后自动重置 */
	private int tickMultiplier = 1;

	/** Rotating first process so shared output/energy constraints cannot permanently favor slot zero. */
	private int processStartCursor = 0;
	/** Prevents repeated factory-wide fluid scans during accelerated sub-ticks. */
	private long lastFluidFullCacheTick = Long.MIN_VALUE;
	/** Prevents repeated recipe scans used only to reserve multi-fluid lanes. */
	private long lastFluidReservationTick = Long.MIN_VALUE;
	/** tick 标记本次扫描；配方代际决定跨 tick 输入身份与流体模板的有效期。 */
	private long reservedPbRecipeCacheTick = Long.MIN_VALUE;
	private long reservedPbRecipeCacheVersion = Long.MIN_VALUE;

	/** @param context PB配方处理上下文 @param logPrefix 日志前缀 */
	@SuppressWarnings("unchecked")
	public PbRecipeProcessor(PbRecipeContext context, String logPrefix) {
		this.context = context;
		this.logPrefix = logPrefix;
		int processes = context.processes();
		this.pbOperatingTicks = new int[processes];
		this.syncedOperatingTicks = new int[processes];
		this.pbProcessing = new boolean[processes];
		this.emptyFactoryProcesses = new boolean[processes];
		this.pbProcessingTime = new int[processes];
		this.laneStates = new int[processes];
		this.laneFailures = new LaneFailure[processes];
		this.paidWork = new PbRecipeProcessorStateHelper.PaidWork[processes];
		this.paidWorkCache = new PbPaidWorkCache(processes);
		this.factoryPendingAttempted = new boolean[processes];
		this.restoredLegacyProgress = new boolean[processes];
		this.legacyInputs = new ItemStack[processes];
		this.pausedWork = new PbPausedWorkBuffer(processes);
		this.resumePaidCycle = new boolean[processes];
		Arrays.fill(legacyInputs, ItemStack.EMPTY);
		this.smeltingCache = new SmeltingRecipeCache(processes);
		this.smeltingWork = new SmeltingWorkState(context, this, processes);
		this.cachedPbRecipes = new CentrifugeRecipe[processes];
		this.reservedPbInputs = new ItemStack[processes];
		this.reservedPbRecipes = new CentrifugeRecipe[processes];
		this.reservedPbFluids = new FluidStack[processes];
		this.reservedFluidTypes = new FluidStack[processes];
		this.energyCache = new PbRecipeEnergyCache(context);
		// 子组件：查找器自拥有缓存；输出聚合器自拥有 pending 缓冲；
		// 万象处理器持有共享数组引用（Java 数组为引用语义，本类对其的变更对万象处理器可见，反之亦然）
		this.recipeFinder = new PbRecipeFinder(context);
		// 每进程独立的输出聚合器（避免多进程在同一 tick 内处理不同蜜脾时配方切换强制 flush 其他进程的 pending 输出）
		this.recipeCompleters = new PbRecipeCompleter[processes];
		for (int i = 0; i < processes; i++) {
			this.recipeCompleters[i] = new PbRecipeCompleter(context, i);
		}
		this.factoryOutputBatch = new PbFactoryOutputBatch(context, recipeCompleters);
		for (PbRecipeCompleter completer : recipeCompleters) {
			completer.setFactoryOutputBatch(factoryOutputBatch);
		}
		this.myriadHandler = new MyriadCreationsHandler(context, logPrefix,
				pbOperatingTicks, pbProcessing, pbProcessingTime, cachedPbRecipes, recipeFinder, recipeCompleters);
	}

	/** 设置本 tick 的批量倍率（加速模组场景下 N 倍产出跳过 N-1 次重复 tick，使用后自动重置） */
	public void setTickMultiplier(int multiplier) {
		this.tickMultiplier = Math.max(1, multiplier);
	}

	/**
	 * 取出当前批量倍率并重置为 1。
	 * <p>
	 * 工厂包含多个独立进程，倍率必须由工厂循环在入口处只消费一次，
	 * 然后为每个进程分别设置；不能让第一个进程在内部消费掉共享字段。
	 */
	public int consumeTickMultiplier() {
		int multiplier = tickMultiplier;
		tickMultiplier = 1;
		return multiplier;
	}

	/** 卸载只释放近期模板保留根；已付、暂停和待交付资产仍由各自状态持有。 */
	public void clearTransientCaches() {
		factoryOutputBatch.abandon();
		clearReservedPbRecipeCache();
		paidWorkCache.clear();
		Arrays.fill(laneFailures, null);
		for (PbRecipeCompleter completer : recipeCompleters) completer.clearTransientFailures();
		myriadHandler.clearTransientFailures();
	}

	/** 升级、配置及保存边界撤销尚未执行的刻末票据；已付资产仍留原缓冲。 */
	public void cancelDeferredOutput() {
		factoryOutputBatch.cancelDeferredOutput();
	}

	public void beginFactoryOutputBatch(int processStart) {
		factoryOutputBatch.beforeOwnerMutation();
		if (factoryPassActive) throw new IllegalStateException("Factory processing pass already active");
		factoryPassActive = true;
		try {
			drainFactoryPreparedPending(processStart);
			factoryOutputBatch.begin();
			factoryOutputBatch.beginPreparation();
		} catch (RuntimeException | Error failure) {
			factoryPassActive = false;
			Arrays.fill(factoryPendingAttempted, false);
			throw failure;
		}
	}

	/** 旧产物在新生产前合并；未结清支付、未扣输入和旧格式继续走各进程原有恢复路径。 */
	private void drainFactoryPreparedPending(int processStart) {
		Level level = context.level();
		if (level == null || level.isClientSide || !context.canFunction() || context.hasUnresolvedInput()
				|| invalidCommittedPending != null || invalidPaidWork != null
				|| myriadHandler.hasUnresolvedState()) return;
		boolean batchStarted = false;
		try {
			for (int offset = 0; offset < recipeCompleters.length; offset++) {
				int lane = (processStart + offset) % recipeCompleters.length;
				try {
					PbRecipeCompleter owner = recipeCompleters[lane];
					if (!owner.hasPaidPendingOutputs()) continue;
					recoverKnownPayment(lane);
					if (MekResourceCentrifuge.blocked(context, lane)) continue;
					if (!batchStarted) {
						factoryOutputBatch.begin();
						batchStarted = true;
					}
					factoryPendingAttempted[lane] = factoryOutputBatch.defer(owner, lane);
				} catch (RuntimeException | LinkageError failure) {
					reportLaneFailure(lane, "付款恢复或已付产物排空", failure);
				}
			}
		} finally {
			if (batchStarted) factoryOutputBatch.finish();
		}
	}

	public void finishFactoryOutputBatch() {
		factoryOutputBatch.endPreparation();
		try {
			factoryOutputBatch.finish(true);
		} finally {
			factoryPassActive = false;
			Arrays.fill(factoryPendingAttempted, false);
		}
	}

	public int getAndAdvanceProcessStart(int processCount) {
		if (processCount <= 1) return 0;
		int start = Math.floorMod(processStartCursor, processCount);
		processStartCursor = (start + 1) % processCount;
		return start;
	}

	// ===== 入口缓存刷新（由 processPbRecipesAndUpdate 调用）=====
	/** 刷新流体槽满载状态缓存（入口调用一次，替代原 tryProcessPbRecipe 内的入口刷新；flush 后的刷新保留，finally 块刷新已移除以精简高频路径） */
	public void refreshFluidTankFullCache(PbRecipeContext context) {
		cachedFluidTankFull = !context.productivebeesgenesis$isDirectAeOutputEnabled()
				&& context.areAllFluidTanksFull() && !context.canAllocateNewFluidTank();
		Level level = context.level();
		lastFluidFullCacheTick = level == null ? Long.MIN_VALUE : level.getGameTime();
	}

	/** Refreshes the full-tank snapshot once per real game tick. */
	public void refreshFluidTankFullCacheForTick(PbRecipeContext context) {
		Level level = context.level();
		long tick = level == null ? Long.MIN_VALUE : level.getGameTime();
		if (tick == lastFluidFullCacheTick) return;
		refreshFluidTankFullCache(context);
	}

	/** 刷新能量和操作数缓存（入口调用一次，替代原 tryProcessPbRecipe 内的每次刷新；升级变更下次入口自动失效） */
	public void refreshEnergyAndOpsCache(PbRecipeContext context) {
		cachedEnergyPerTick = MekExtrasUpgradeSemantics.energyPerTick(
				context.hasCreativeUpgrade(), com.ayoshiko.productivebeesgenesis.util.ForgeEnergyUnits.toFe(context.energyContainer().getEnergyPerTick()));
		cachedOperationsPerTick = context.operationsPerTick();
	}

	/**
	 * Reserves active multi-fluid output types once per real game tick (implementation moved to
	 * {@link PbRecipeProcessorStateHelper#reserveActiveFluidOutputTypes}).
	 */
	public void reserveActiveFluidOutputTypes(List<IInventorySlot> inputSlots) {
		Level level = context.level();
		long tick = level == null ? Long.MIN_VALUE : level.getGameTime();
		long version = ProductiveBeesGenesis.RECIPE_VERSION.get();
		if (tick == lastFluidReservationTick && reservedPbRecipeCacheVersion == version
				&& reservedPbRecipeLevel == level) return;
		if (level == null || context.fluidOutputTankCount() <= 1) return;
		// 配方或世界变化撤销旧模板；已付产物仍由正式车道缓冲持有。
		checkRecipeVersion();
		if (reservedPbRecipeLevel != level) clearReservedPbRecipeCache();
		reservedPbRecipeLevel = level;
		lastFluidReservationTick = tick;
		reservedPbRecipeCacheTick = tick;
		reservedPbRecipeCacheVersion = version;
		PbRecipeProcessorStateHelper.reserveActiveFluidOutputTypes(context, inputSlots, recipeFinder,
				reservedPbInputs, reservedPbRecipes, reservedPbFluids, reservedFluidTypes, this);
	}

	/** 预留扫描已取得各槽当前输入；同次工厂公平预算复用它，失败槽仍重新读取。 */
	public int countFactoryInputLanes(List<IInventorySlot> inputSlots) {
		Level level = context.level();
		boolean cached = level != null && reservedPbRecipeLevel == level
				&& reservedPbRecipeCacheTick == level.getGameTime()
				&& reservedPbRecipeCacheVersion == ProductiveBeesGenesis.RECIPE_VERSION.get();
		int count = 0;
		for (int lane = 0; lane < inputSlots.size(); lane++) {
			try {
				ItemStack input = cached ? reservedPbInputs[lane] : null;
				if (input == null) input = inputSlots.get(lane).getStack();
				if (!input.isEmpty()) count++;
				markLaneRecovery(lane, "输入资格读取");
			} catch (RuntimeException | LinkageError failure) {
				reportLaneFailure(lane, "输入资格读取", failure);
			}
		}
		return count;
	}

	// ===== SMELTING配方缓存检查 =====

	/** 检查配方版本号是否变更，变更则清空所有缓存（每 gameTick 仅查询一次 RECIPE_VERSION，避免 256x 下高频 volatile 读） */
	private void checkRecipeVersion() {
		// 先读取版本号再做 gameTick 短路。热重载可能在同一个 gameTick 内完成，
		// 若先按 tick 返回，会让旧的 SMELTING/PB/能量缓存多保留一 tick。
		long currentVersion = ProductiveBeesGenesis.RECIPE_VERSION.get();
		Level level = context.level();
		if (level != null) {
			long currentGameTime = level.getGameTime();
			if (currentGameTime == lastCheckedGameTick && lastRecipeVersion == currentVersion) {
				return; // 本 gameTick 已检查过
			}
			lastCheckedGameTick = currentGameTime;
		}
		if (lastRecipeVersion != currentVersion) {
			paidWorkCache.clear();
			clearSmeltingCacheAll();
			recipeFinder.clearCaches();
			// 失效 ticksForBaseCache（配方重载可能伴随升级配置变化，强制下次重新计算）
			energyCache.clear();
			// 失效万象处理器的 getTicksForBase 缓存
			myriadHandler.clearCachedTicksForBase();
			// v2.0.9 修复产物锁定 bug：配方版本变更时重置所有 completer
			// 防止配方重载后 completer 持有旧配方的 pendingRecipeOutputs 引用
			for (int i = 0; i < recipeCompleters.length; i++) {
				if (!recipeCompleters[i].hasPaidPendingOutputs()) {
					recipeCompleters[i].resetPendingRecipe();
				}
			}
			lastRecipeVersion = currentVersion;
		}
	}

	/** 清空所有进程的 SMELTING 配方缓存和 PB 配方引用（配方重载时调用） */
	public void clearSmeltingCacheAll() {
		cancelDeferredOutput();
		smeltingCache.clearAll();
		Arrays.fill(cachedPbRecipes, null);
		clearReservedPbRecipeCache();
	}

	/** 当前扫描中的完整输入身份仍匹配时，正式处理复用已查询的 PB 配方。 */
	boolean hasReservedPbRecipe(int processIndex, ItemStack input) {
		Level level = context.level();
		long tick = level == null ? Long.MIN_VALUE : level.getGameTime();
		return processIndex >= 0 && processIndex < reservedPbInputs.length
				&& reservedPbRecipeCacheTick == tick
				&& reservedPbRecipeCacheVersion == ProductiveBeesGenesis.RECIPE_VERSION.get()
				&& reservedPbRecipeLevel == level && reservedPbInputs[processIndex] != null
				&& ItemStack.isSameItemSameTags(reservedPbInputs[processIndex], input);
	}

	/** 读取已验证命中的本 tick PB 配方结果；调用方应先检查 {@link #hasReservedPbRecipe}。 */
	@Nullable
	CentrifugeRecipe getReservedPbRecipe(int processIndex) {
		return processIndex < 0 || processIndex >= reservedPbRecipes.length
				? null : reservedPbRecipes[processIndex];
	}

	/** 配方重载、世界切换或卸载时释放车道输入身份与流体模板。 */
	private void clearReservedPbRecipeCache() {
		Arrays.fill(reservedPbInputs, null);
		Arrays.fill(reservedPbRecipes, null);
		Arrays.fill(reservedPbFluids, null);
		Arrays.fill(reservedFluidTypes, null);
		reservedPbRecipeLevel = null;
		lastFluidReservationTick = Long.MIN_VALUE;
		reservedPbRecipeCacheTick = Long.MIN_VALUE;
		reservedPbRecipeCacheVersion = Long.MIN_VALUE;
	}

	/** 扩展资源与已付费工作独立于 PB 物品配方；不伪造一个空产物配方。 */
	public boolean acceptsResourceInput(ItemStack input) { return MekResourceCentrifuge.accepts(context, input); }
	public boolean allowsNewResourceInput(ItemStack input) {
		return context instanceof net.minecraft.world.level.block.entity.BlockEntity host
				&& com.ayoshiko.productivebeesgenesis.resource.ResourceInputAdmission.allows(host, input);
	}
	public boolean hasResourceWork(int lane) {
		return invalidCommittedPending != null || invalidPaidWork != null || paidWork[lane] != null
				|| restoredLegacyProgress[lane] || recipeCompleters[lane].hasPaidPendingOutputs()
				|| pausedWork.hasInput(context.inputSlot(lane).getStack())
				|| MekResourceCentrifuge.hasWork(context, lane);
	}

	/** 已付旧配方允许完整原输入重新入槽；只提供恢复资格，不创建新生产配方。 */
	public boolean hasRetainedInput(ItemStack input) {
		if (input.isEmpty() || invalidPaidWork != null || invalidCommittedPending != null) return false;
		for (int lane = 0; lane < paidWork.length; lane++) {
			if (paidWork[lane] != null && paidWork[lane].matches(input)) return true;
			if (restoredLegacyProgress[lane]
					&& ItemStack.isSameItemSameTags(legacyInputs[lane], input)) return true;
		}
		return pausedWork.hasInput(input);
	}

	/** 在父类加工和自动整理前释放已换料的普通车道。 */
	public void reconcileInputWork() {
		factoryOutputBatch.beforeOwnerMutation();
		if (context.level() == null || context.level().isClientSide || context.hasUnresolvedInput()) return;
		for (int lane = 0; lane < paidWork.length; lane++) {
			// 前一车道可能刚停入缓冲，必须逐车道读取，不能固定整轮的空状态。
			if (paidWork[lane] == null && !restoredLegacyProgress[lane] && !pausedWork.hasPausedWork()) continue;
			reconcileInputWork(lane, context.inputSlot(lane).getStack());
		}
	}

	/** 普通换料保管原周期后释放车道；未知付款和冻结未扣输入仍由原缓冲阻断。 */
	private void reconcileInputWork(int lane, ItemStack input) {
		if (paidWork[lane] == null && !restoredLegacyProgress[lane] && !pausedWork.hasPausedWork()) return;
		if (context.level() == null || context.level().isClientSide
				|| invalidPaidWork != null || invalidCommittedPending != null
				|| recipeCompleters[lane].hasPaidPendingOutputs()
				|| MekResourceCentrifuge.hasWork(context, lane)) return;
		var active = paidWork[lane];
		boolean legacy = restoredLegacyProgress[lane];
		boolean matches = active != null ? active.matches(input)
				: legacy && ItemStack.isSameItemSameTags(legacyInputs[lane], input);
		if ((active != null || legacy) && !matches) {
			if (legacy && !legacyInputs[lane].isEmpty()) {
				pausedWork.restoreReservation(lane, null, legacyInputs[lane], context.level().registryAccess());
			}
			if (pbOperatingTicks[lane] > 0
					&& !pausedWork.park(lane, pbOperatingTicks[lane], pbProcessingTime[lane])) return;
			releasePaidWork(lane);
			restoredLegacyProgress[lane] = false;
			legacyInputs[lane] = ItemStack.EMPTY;
			PbRecipeProcessorStateHelper.resetPbState(lane, pbProcessing, pbOperatingTicks,
					pbProcessingTime, cachedPbRecipes, recipeCompleters[lane]);
			context.productivebeesgenesis$markForSave();
		}
		if (paidWork[lane] != null || restoredLegacyProgress[lane] || input.isEmpty()) return;
		var restored = pausedWork.take(lane, input);
		if (restored == null) return;
		paidWork[lane] = restored.work;
		restoredLegacyProgress[lane] = restored.work == null;
		legacyInputs[lane] = restored.work == null ? restored.input : ItemStack.EMPTY;
		pbOperatingTicks[lane] = restored.progress;
		pbProcessingTime[lane] = restored.processingTime;
		resumePaidCycle[lane] = true;
		context.productivebeesgenesis$markForSave();
	}

	private void releasePaidWork(int lane) {
		paidWork[lane] = null;
		resumePaidCycle[lane] = false;
		pausedWork.release(lane);
	}

	public boolean hasUnresolvedWork() {
		if (smeltingWork.hasUnresolved()) return true;
		if (invalidCommittedPending != null || invalidPaidWork != null || myriadHandler.hasUnresolvedState()) return true;
		for (PbRecipeCompleter completer : recipeCompleters) {
			if (completer.invalidPending() || completer.paymentRequest() != null) return true;
		}
		return false;
	}

	/** 检查指定进程的输入是否有SMELTING配方（委托 SmeltingRecipeCache，带缓存优化） */
	public boolean hasSmeltingRecipe(int process, ItemStack input) {
		reconcileInputWork(process, input);
		if (acceptsResourceInput(input) || hasResourceWork(process)) return false;
		checkRecipeVersion();
		return smeltingCache.hasSmeltingRecipe(process, input, context::containsSmeltingInput);
	}

	/** 重置指定进程的SMELTING配方缓存（输入为空时调用） */
	public void resetSmeltingCache(int process) {
		smeltingCache.resetSmeltingCache(process);
	}

	/** 仅放置流程可用同一旧方块物品的库存组件补全身份，普通 tick 不认领后来放入的材料。 */
	void bindLegacyInputsFromPlacedItem(ItemStack source) {
		if (invalidPaidWork != null || invalidCommittedPending != null
				|| !(context instanceof TileEntityMekanism tile)) return;
		var data = com.ayoshiko.productivebeesgenesis.port.ForgeComponents.get(source, DataComponents.BLOCK_ENTITY_DATA);
		if (data == null) return;
		CompoundTag saved = data.copyTag();
		if (saved.contains(NBT_PAID_WORK)
				|| !saved.contains("productivebeesgenesis_pb_progress", Tag.TAG_INT_ARRAY)) return;
		int[] progress = saved.getIntArray("productivebeesgenesis_pb_progress");
		var savedInventory = MachineInventoryNbt.decode(tile, saved);
		var restoredInventory = tile.getInventorySlots(null);
		if (savedInventory == null || MachineInventoryNbt.blocked(tile)) return;
		boolean changed = false;
		for (int process = 0; process < restoredLegacyProgress.length && process < progress.length; process++) {
			if (!restoredLegacyProgress[process] || !legacyInputs[process].isEmpty() || paidWork[process] != null
					|| progress[process] <= 0 || progress[process] != pbOperatingTicks[process]) continue;
			IInventorySlot input = context.inputSlot(process);
			int savedIndex = restoredInventory.indexOf(input);
			if (savedIndex < 0) continue;
			ItemStack savedInput = savedInventory[savedIndex];
			if (savedInput.isEmpty() || !ItemStack.matches(savedInput, input.getStack())) continue;
			legacyInputs[process] = savedInput.copyWithCount(1);
			pausedWork.restoreReservation(process, null, legacyInputs[process], tile.getLevel().registryAccess());
			changed = true;
		}
		if (changed) context.productivebeesgenesis$markForSave();
	}

	// ===== PB配方处理主流程 =====

	/** 尝试PB离心配方处理（单进程，万象创世走特殊路径） */
	public boolean tryProcessPbRecipe(int processIndex) {
		return tryProcessPbRecipe(processIndex, null);
	}

	/** 尝试PB离心配方处理（单进程，接受外部预查找的 PB 配方） */
	public boolean tryProcessPbRecipe(int processIndex, CentrifugeRecipe preFoundRecipe) {
		return tryProcessPbRecipe(processIndex, preFoundRecipe, Long.MAX_VALUE);
	}

	/** Processes one lane without allowing it to consume another lane's reserved energy. */
	public boolean tryProcessPbRecipe(int processIndex, CentrifugeRecipe preFoundRecipe,
			long energyBudget) {
		try {
			factoryOutputBatch.beforeOwnerMutation();
			return tryProcessPbRecipeInternal(processIndex, preFoundRecipe, energyBudget);
		} catch (RuntimeException | LinkageError failure) {
			reportLaneFailure(processIndex, "processing", failure);
			return false;
		} finally {
			if (!factoryPassActive) finishLaneAttempt(processIndex);
		}
	}

	private boolean tryProcessPbRecipeInternal(int processIndex, CentrifugeRecipe preFoundRecipe,
			long energyBudget) {
		Level level = context.level();
		if (level == null || level.isClientSide) return false;
		if (!context.canFunction() || context.hasUnresolvedInput() || smeltingWork.blocked(processIndex)
				|| invalidCommittedPending != null || invalidPaidWork != null) return false;
		checkRecipeVersion();
		PbRecipeCompleter completer = recipeCompleters[processIndex];
		if (MekResourceCentrifuge.blocked(context, processIndex)) return false;
		recoverKnownPayment(processIndex);
		if (completer.hasPaidPendingOutputs()) {
			if (factoryPendingAttempted[processIndex]
					|| !PbRecipeFlushHelper.flushCompleted(completer, processIndex)) {
				pbProcessing[processIndex] = false;
				return false;
			}
			markLaneRecovery(processIndex, "付款恢复或已付产物排空");
			markLaneRecovery(processIndex, "配方查找或空槽排空");
			finishLaneAttempt(processIndex);
		}
		if (!myriadHandler.drainPendingOutputs(processIndex)) return false;

		ItemStack input = context.inputSlot(processIndex).getStack();
		reconcileInputWork(processIndex, input);
		if (input.isEmpty()) {
			clearPbState(processIndex);
			return false;
		}
		if (restoredLegacyProgress[processIndex] && MekResourceCentrifuge.hasWork(context, processIndex)) {
			restoredLegacyProgress[processIndex] = false;
		}
		if (restoredLegacyProgress[processIndex]
				&& !ItemStack.isSameItemSameTags(legacyInputs[processIndex], input)) return false;
		PbRecipeProcessorStateHelper.PaidWork work = paidWork[processIndex];
		if (work != null && !work.matches(input)) {
			pbProcessing[processIndex] = false;
			context.setPbActiveState(false, processIndex);
			return false;
		}
		int virtualTicks = Math.max(1, tickMultiplier);
		tickMultiplier = 1;
		long availableEnergy = Math.min(ForgeEnergyUnits.toFe(context.energyContainer().getEnergy()), Math.max(0L, energyBudget));
		if (work == null && !restoredLegacyProgress[processIndex]) {
			var resourceResult = MekResourceCentrifuge.tick(context, processIndex, virtualTicks, energyBudget,
					(paid, required, working) -> {
						pbOperatingTicks[processIndex] = paid;
						pbProcessingTime[processIndex] = required;
						pbProcessing[processIndex] = working;
						context.setPbActiveState(working, processIndex);
					}, completer, recipeFinder);
			if (resourceResult != com.ayoshiko.productivebeesgenesis.resource.ResourceCentrifugeProcessor.Result.UNMANAGED) {
				boolean working = resourceResult == com.ayoshiko.productivebeesgenesis.resource.ResourceCentrifugeProcessor.Result.WORKING;
				pbProcessing[processIndex] = working;
				context.setPbActiveState(working, processIndex);
				if (working && pbOperatingTicks[processIndex] == 0) completeLaneRecovery(processIndex);
				return working;
			}
		}
		boolean myriad = MyriadCreationsEventHandler.isMyriadCreationsHoneycomb(input)
				|| MyriadCreationsEventHandler.isMyriadCreationsCombBlock(input);
		if (myriad) {
			if (!MyriadCreationsEventHandler.isMyriadCreationsEnabled()) return false;
			if (work == null) {
				work = paidWorkCache.get(processIndex, input, null, context.baseTicksRequired(), level.registryAccess());
				if (restoredLegacyProgress[processIndex]) {
					pausedWork.restoreReservation(processIndex, work, ItemStack.EMPTY, level.registryAccess());
				} else if (!pausedWork.reserve(processIndex, work, level.registryAccess())) return false;
				paidWork[processIndex] = work;
				restoredLegacyProgress[processIndex] = false;
			}
			boolean result = myriadHandler.tryProcessMyriadCreations(processIndex, input,
					cachedEnergyPerTick, cachedOperationsPerTick, virtualTicks, availableEnergy,
					resumePaidCycle[processIndex]);
			if (pbOperatingTicks[processIndex] == 0 && !completer.paymentPending()) releasePaidWork(processIndex);
			context.productivebeesgenesis$markForSave();
			if (result && pbOperatingTicks[processIndex] == 0) completeLaneRecovery(processIndex);
			return result;
		}
		CentrifugeRecipe pbRecipe;
		if (work == null) {
			pbRecipe = preFoundRecipe != null ? preFoundRecipe : recipeFinder.findPbRecipe(input);
			if (pbRecipe == null) {
				pbProcessing[processIndex] = false;
				return false;
			}
			int baseTicks = pbRecipe.getProcessingTime();
			if (baseTicks <= 0) baseTicks = context.baseTicksRequired();
			work = paidWorkCache.get(processIndex, input, pbRecipe, baseTicks, level.registryAccess());
			if (restoredLegacyProgress[processIndex]) {
				pausedWork.restoreReservation(processIndex, work, ItemStack.EMPTY, level.registryAccess());
				paidWork[processIndex] = work;
			}
			restoredLegacyProgress[processIndex] = false;
		}
		pbRecipe = work.recipe;
		cachedPbRecipes[processIndex] = pbRecipe;
		CentrifugeRecipe recipeValue = pbRecipe;
		int processingTime = energyCache.getCachedTicksForBase(work.baseTicks);
		pbProcessingTime[processIndex] = processingTime;

		long currentGameTime = level.getGameTime();
		if (currentGameTime - lastMaxOpsRefreshTick >= MAX_OPS_REFRESH_INTERVAL && ModConfig.SERVER != null) {
			cachedMaxOpsPerTick = ModConfig.SERVER.mekCentrifugeMaxOpsPerTick.get();
			lastMaxOpsRefreshTick = currentGameTime;
		}
		int effectiveOps = CentrifugeFactoryCommonLogic.parallelOperations(cachedOperationsPerTick,
				Math.max(1, context.productivityParallelModifier()), cachedMaxOpsPerTick);
		int remainingInput = Math.min(input.getCount(), completer.maximumRepresentableInputs(recipeValue));
		effectiveOps = Math.min(effectiveOps, remainingInput);
		if (effectiveOps <= 0) {
			pbProcessing[processIndex] = false;
			return false;
		}
		boolean outputBlocked = !context.productivebeesgenesis$isDirectAeOutputEnabled()
				&& PbRecipeOutputChecker.isOutputBlocked(context, processIndex, recipeValue,
						PbRecipeOutputChecker.hasItemOutput(context, recipeValue),
						PbRecipeOutputChecker.hasFluidOutput(context, recipeValue), cachedFluidTankFull);
		if (outputBlocked || resumePaidCycle[processIndex]) {
			virtualTicks = Math.min(virtualTicks, Math.max(1, processingTime - pbOperatingTicks[processIndex]));
		}
		PbVirtualTickPlan plan = PbVirtualTickPlan.create(pbOperatingTicks[processIndex], virtualTicks,
				processingTime, effectiveOps, remainingInput, cachedEnergyPerTick, availableEnergy);
		if (plan.executedTicks() <= 0 && plan.completedOperations() <= 0) {
			pbProcessing[processIndex] = false;
			return false;
		}
		int completed = plan.completedOperations();
		PbRecipeCompleter batch = completed == 0 ? null
				: completer.prepareCompleted(recipeValue, completed, level.random.nextLong());
		if (!pausedWork.reserve(processIndex, work, level.registryAccess())) {
			pbProcessing[processIndex] = false;
			return false;
		}
		paidWork[processIndex] = work;
		if (!completer.payForPrepared(batch, input, completed, plan,
				() -> pbOperatingTicks[processIndex] = plan.remainingProgress())) {
			pbProcessing[processIndex] = false;
			return false;
		}
		pbProcessing[processIndex] = true;
		if (pbOperatingTicks[processIndex] == 0) releasePaidWork(processIndex);
		context.productivebeesgenesis$markForSave();
		if (completed > 0) completer.flushCompletedBatch(processIndex);
		if (!context.productivebeesgenesis$isDirectAeOutputEnabled()) {
			cachedFluidTankFull = context.areAllFluidTanksFull() && !context.canAllocateNewFluidTank();
		}
		if (batch != null) completeLaneRecovery(processIndex);
		return true;
	}

	/**
	 * 排空「已扣除输入但尚未写出」的产物。
	 * <br/>
	 * 输入槽为空时上层会跳过 {@link #tryProcessPbRecipe}，但延迟提交（产物种类多于输出槽）
	 * 或直输 AE 回退留下的 pending 必须继续排空，否则产物会滞留在不可见缓冲里。
	 *
	 * @param processIndex 进程索引
	 * @return true 表示 pending 已全部写出
	 */
	public boolean drainCommittedPendingOutputs(int processIndex) {
		factoryOutputBatch.beforeOwnerMutation();
		if (invalidCommittedPending != null || invalidPaidWork != null) return false;
		if (processIndex < 0 || processIndex >= recipeCompleters.length) return false;
		PbRecipeCompleter completer = recipeCompleters[processIndex];
		if (MekResourceCentrifuge.blocked(context, processIndex)) return false;
		if (!myriadHandler.drainPendingOutputs(processIndex)) return false;
		recoverKnownPayment(processIndex);
		if (!completer.hasPaidPendingOutputs()) return false;
		if (factoryPendingAttempted[processIndex]) return false;
		boolean drained = PbRecipeFlushHelper.flushCompleted(completer, processIndex);
		if (drained) {
			markLaneRecovery(processIndex, "付款恢复或已付产物排空");
			markLaneRecovery(processIndex, "配方查找或空槽排空");
			markLaneRecovery(processIndex, "本地输出排空");
			finishLaneAttempt(processIndex);
		}
		return drained;
	}

	/** 空进程只在进入空闲时清理一次，已提交产物仍每刻重试排空。 */
	public void updateFactoryInputState(int process, boolean empty) {
		if (!empty) {
			emptyFactoryProcesses[process] = false;
			return;
		}
		drainCommittedPendingOutputs(process);
		if (!emptyFactoryProcesses[process]) {
			resetSmeltingCache(process);
			resetPbState(process);
			context.productivebeesgenesis$onProcessDeactivated(process);
			emptyFactoryProcesses[process] = true;
		}
	}

	/** 查找匹配输入物品的PB离心配方 — 委托给 {@link PbRecipeFinder}，保留为公共方法供外部调用方使用 */
	@Nullable
	public CentrifugeRecipe findPbRecipe(ItemStack input) {
		return recipeFinder.findPbRecipe(input);
	}

	/** Returns whether this processor's host has the byproduct destruction upgrade installed. */
	boolean suppressesUselessByproducts() {
		return context.suppressesUselessByproducts();
	}

	// ===== 辅助方法 =====

	/** 失效 ticksForBaseCache（委托给 {@link PbRecipeEnergyCache#clear}） */
	public void clearTicksForBaseCache() {
		cancelDeferredOutput();
		energyCache.clear();
	}

	/** Clears all per-process PB state (implementation moved to {@link PbRecipeProcessorStateHelper#clearPbState}). */
	private void clearPbState(int processIndex) {
		factoryOutputBatch.beforeOwnerMutation();
		reconcileInputWork(processIndex, context.inputSlot(processIndex).getStack());
		if (paidWork[processIndex] != null || restoredLegacyProgress[processIndex]) {
			pbProcessing[processIndex] = false;
			context.setPbActiveState(false, processIndex);
			return;
		}
		PbRecipeProcessorStateHelper.clearPbState(processIndex, pbProcessing, pbOperatingTicks, pbProcessingTime,
				cachedPbRecipes, recipeCompleters[processIndex],
				context);
	}

	/**
	 * Resets per-process PB progress without touching the active-state flag (implementation moved to
	 * {@link PbRecipeProcessorStateHelper#resetPbState}).
	 */
	public void resetPbState(int processIndex) {
		factoryOutputBatch.beforeOwnerMutation();
		ItemStack input = context.inputSlot(processIndex).getStack();
		if (input.isEmpty()) paidWorkCache.forget(processIndex);
		reconcileInputWork(processIndex, input);
		if (paidWork[processIndex] != null || restoredLegacyProgress[processIndex]) {
			pbProcessing[processIndex] = false;
			return;
		}
		PbRecipeProcessorStateHelper.resetPbState(processIndex, pbProcessing, pbOperatingTicks, pbProcessingTime,
				cachedPbRecipes,
				recipeCompleters[processIndex]);
	}

	public LaneState getLaneState(int lane) {
		return LANE_STATES[laneStates[lane]];
	}

	/** 只刷新持久所有者状态；未实际重试的准备故障继续显示。 */
	public void refreshLaneState(int lane) {
		refreshOwnedLaneState(lane);
	}

	/** 只在原工作已实际结算或排空后结束故障期；真实未决资产仍由所有者状态显示。 */
	public void completeLaneRecovery(int lane) {
		markLaneRecovery(lane, "processing");
		if (!factoryPassActive) finishLaneAttempt(lane);
	}

	/** 单个准备／通知阶段成功只确认其原首因，收尾前的新失败会撤销本次确认。 */
	public void markLaneRecovery(int lane, String phase) {
		LaneFailure first = laneFailures[lane];
		if (first != null && first.phase.equals(phase)) first.recoveryConfirmed = true;
	}

	/** 所有者状态在处理结束后再发布；只有本次实际重试恢复才记录恢复。 */
	public void finishLaneAttempt(int lane) {
		refreshOwnedLaneState(lane);
		logLaneRecovery(lane);
	}

	private void logLaneRecovery(int lane) {
		LaneFailure first = laneFailures[lane];
		if (first == null || !first.recoveryConfirmed || getLaneState(lane) != LaneState.READY) return;
		laneFailures[lane] = null;
		LogThrottle.infoWithCooldown("centrifuge_lane_recovery", 60_000L,
				"{} 车道 {} 已恢复，位置 {}，原失败阶段 {}，付款请求 {}，首因 {}，期间重复 {} 次",
				logPrefix, lane, first.position, first.phase, first.paymentRequest, first.cause.toString(), first.repeats);
	}

	private void refreshOwnedLaneState(int lane) {
		LaneFailure first = laneFailures[lane];
		laneStates[lane] = first != null && !first.recoveryConfirmed
				? LaneState.PROCESSING_FAILED.ordinal() : LaneState.READY.ordinal();
		PbRecipeCompleter owner = recipeCompleters[lane];
		LaneState smeltingState = smeltingWork.laneState(lane);
		if (smeltingState != null) {
			laneStates[lane] = smeltingState.ordinal();
		} else if (owner.outputUncertainPending()) {
			laneStates[lane] = LaneState.OUTPUT_UNCERTAIN.ordinal();
		} else if (owner.paymentPending()) {
			laneStates[lane] = (owner.knownPaymentPending() ? LaneState.PAYMENT_PENDING : LaneState.PAYMENT_UNCERTAIN).ordinal();
		} else if (owner.invalidPending() || invalidCommittedPending != null || invalidPaidWork != null
				|| context.hasUnresolvedInput()) {
			laneStates[lane] = LaneState.INPUT_UNCERTAIN.ordinal();
		} else if (MekResourceCentrifuge.suspended(context, lane)) {
			laneStates[lane] = LaneState.RESOURCE_UNCERTAIN.ordinal();
		} else if (PbRecipeFlusher.outputBlocked(context, lane)) {
			laneStates[lane] = LaneState.OUTPUT_UNCERTAIN.ordinal();
		}
	}

	public void reportLaneFailure(int lane, String phase, Throwable failure) {
		boolean firstReport = laneFailures[lane] == null;
		if (firstReport) {
			BlockPos position = context instanceof BlockEntity entity ? entity.getBlockPos().immutable() : null;
			laneFailures[lane] = new LaneFailure(phase, failure, position, recipeCompleters[lane].paymentRequest());
		}
		LaneFailure first = laneFailures[lane];
		first.recoveryConfirmed = false;
		laneStates[lane] = LaneState.PROCESSING_FAILED.ordinal();
		refreshOwnedLaneState(lane);
		pbProcessing[lane] = false;
		context.productivebeesgenesis$onProcessDeactivated(lane);
		if (firstReport) {
			LogThrottle.errorWithCooldown("centrifuge_lane_failure", 60_000L,
					"{} 车道 {} 的 {} 失败，位置 {}，付款请求 {}，原输入与已付状态保留",
					logPrefix, lane, first.phase, first.position, first.paymentRequest, first.cause);
		} else {
			first.repeats++;
			long now = System.nanoTime();
			if (now - first.lastSummaryNanos >= 60_000_000_000L) {
				first.lastSummaryNanos = now;
				LogThrottle.warnWithCooldown("centrifuge_lane_failure", 60_000L,
						"离心机车道故障仍在保管，位置 {}，车道 {}，阶段 {}，付款请求 {}，首因 {}，期间重复 {} 次",
						first.position, lane, first.phase, first.paymentRequest, first.cause.toString(), first.repeats);
			}
		}
	}

	// ===== 客户端同步和持久化 =====

	/**
	 * Returns whether the given process is currently PB-processing (implementation moved to
	 * {@link PbRecipeProcessorStateHelper#isPbProcessing}).
	 */
	public boolean isPbProcessing(int process) {
		return PbRecipeProcessorStateHelper.isPbProcessing(pbProcessing, process);
	}

	/** PB progress 0.0~1.0 (implementation moved to {@link PbRecipeProcessorStateHelper#getPbScaledProgress}). */
	public double getPbScaledProgress(int i, int process) {
		return PbRecipeProcessorStateHelper.getPbScaledProgress(i, process, pbProcessingTime, syncedOperatingTicks,
			context.baseTicksRequired());
	}

	/**
	 * Syncs PB progress to the tracked arrays (implementation moved to
	 * {@link PbRecipeProcessorStateHelper#tickProgressSync}).
	 */
	public void tickProgressSync() {
		progressSyncCounter = PbRecipeProcessorStateHelper.tickProgressSync(progressSyncCounter, context.processes(),
				pbOperatingTicks,
				syncedOperatingTicks);
	}

	/**
	 * Adds PB progress DataSlot trackers (implementation moved to
	 * {@link PbRecipeProcessorStateHelper#addContainerTrackers}).
	 */
	public void addContainerTrackers(MekanismContainer container) {
		PbRecipeProcessorStateHelper.addContainerTrackers(container, context.processes(), syncedOperatingTicks, pbProcessing,
			pbProcessingTime);
		container.trackArray(laneStates);
	}

	private void recoverKnownPayment(int lane) {
		PbRecipeCompleter owner = recipeCompleters[lane];
		if (!owner.paymentPending()) return;
		Level level = context.level();
		if (level == null || level.isClientSide) return;
		owner.recoverKnownPayment(lane, progress -> {
			pbOperatingTicks[lane] = progress;
			if (progress == 0) releasePaidWork(lane);
		});
	}

	SmeltingWorkState smeltingWork() {
		return smeltingWork;
	}

	public boolean canProcessSmeltingLane(int lane) {
		return !smeltingWork.blocked(lane);
	}

	public boolean prepareSmeltingLane(int lane) {
		if (!smeltingWork.blocked(lane)) return true;
		smeltingWork.retryInvalidOnFirstTick(context.level().registryAccess());
		return smeltingWork.retryEnergy() && smeltingWork.retryCompletion(lane);
	}

	public boolean hasInvalidSmeltingData() {
		return smeltingWork.hasInvalidData();
	}

	public void retrySmeltingData(HolderLookup.Provider provider) {
		smeltingWork.retryInvalidData(provider);
	}

	/** 健康时复用原排序数组；只有实际未决输入才排除其来源和目标。 */
	public <T> T[] sortableSmeltingInputs(T[] inputs, java.util.function.ToIntFunction<T> lane) {
		if (!smeltingWork.hasInputLocks()) return inputs;
		return Arrays.stream(inputs).filter(input -> !smeltingWork.inputLocked(lane.applyAsInt(input)))
				.toArray(length -> Arrays.copyOf(inputs, length));
	}

	public boolean smeltingInputLocked(int lane) {
		return smeltingWork.hasInputLocks() && smeltingWork.inputLocked(lane);
	}

	public boolean smeltingOutputLocked(int lane) {
		return smeltingWork.hasOutputLocks() && smeltingWork.outputLocked(lane);
	}

	public boolean hasSmeltingOutputLocks() {
		return smeltingWork.hasOutputLocks();
	}

	public boolean hasSmeltingPaymentPending() {
		return smeltingWork.sharedEnergyBlocked();
	}

	public record SmeltingStatus(int lane, java.util.UUID request, String phase, long energy, String failure) {}

	public java.util.List<SmeltingStatus> smeltingStatus() {
		return smeltingWork.status();
	}

	public void confirmSmeltingSettled(java.util.UUID request) {
		smeltingWork.confirmSettled(request);
	}

	public record PaymentStatus(int lane, java.util.UUID request, long energy) {}

	public java.util.List<PaymentStatus> paymentStatus() {
		var result = new java.util.ArrayList<PaymentStatus>();
		for (int lane = 0; lane < recipeCompleters.length; lane++) {
			var completer = recipeCompleters[lane];
			if (completer.paymentRequest() != null) {
				result.add(new PaymentStatus(lane, completer.paymentRequest(), completer.paymentEnergy()));
			}
		}
		return java.util.List.copyOf(result);
	}

	public void confirmPaymentSettled(java.util.UUID request) {
		factoryOutputBatch.beforeOwnerMutation();
		for (int lane = 0; lane < recipeCompleters.length; lane++) {
			var completer = recipeCompleters[lane];
			if (request.equals(completer.paymentRequest())) {
				pbOperatingTicks[lane] = completer.confirmPayment(request);
				if (pbOperatingTicks[lane] == 0) releasePaidWork(lane);
				context.productivebeesgenesis$markForSave();
				return;
			}
		}
		throw new IllegalStateException("Stale centrifuge payment request");
	}

	/** Persists PB progress to NBT (implementation moved to {@link PbRecipeProcessorStateHelper#saveAdditional}). */
	public void saveAdditional(CompoundTag nbt, HolderLookup.Provider provider) {
		cancelDeferredOutput();
		smeltingWork.save(nbt, provider);
		PbRecipeProcessorStateHelper.saveAdditional(nbt, pbOperatingTicks, pbProcessing, pbProcessingTime);
		myriadHandler.saveAdditional(nbt);
		savePaidWork(nbt, provider);
		if (invalidCommittedPending != null) {
			nbt.put(NBT_COMMITTED_PENDING, invalidCommittedPending.copy());
			return;
		}
		ListTag pendingList = new ListTag();
		for (int i = 0; i < recipeCompleters.length; i++) {
			CompoundTag pending = recipeCompleters[i].saveCommittedPending(provider);
			if (pending == null) continue;
			pending.putInt("process", i);
			pendingList.add(pending);
		}
		if (!pendingList.isEmpty()) nbt.put(NBT_COMMITTED_PENDING, pendingList);
		else nbt.remove(NBT_COMMITTED_PENDING);
	}

	/** Restores PB progress from NBT (implementation moved to {@link PbRecipeProcessorStateHelper#loadAdditional}). */
	public void loadAdditional(CompoundTag nbt, HolderLookup.Provider provider) {
		factoryOutputBatch.beforeOwnerMutation();
		smeltingWork.load(nbt, provider);
		paidWorkCache.clear();
		java.util.Arrays.fill(emptyFactoryProcesses, false);
		PbRecipeProcessorStateHelper.loadAdditional(nbt, pbOperatingTicks, pbProcessing, pbProcessingTime);
		myriadHandler.loadAdditional(nbt);
		loadPaidWork(nbt, provider);
		for (PbRecipeCompleter completer : recipeCompleters) completer.loadCommittedPending(new CompoundTag(), provider);
		invalidCommittedPending = null;
		Tag raw = nbt.get(NBT_COMMITTED_PENDING);
		if (raw == null) return;
		try {
			if (!(raw instanceof ListTag pendingList)
					|| !pendingList.isEmpty() && pendingList.getElementType() != Tag.TAG_COMPOUND)
				throw new IllegalArgumentException("Invalid committed output list");
			var seen = new java.util.BitSet(recipeCompleters.length);
			for (Tag value : pendingList) {
				var pending = (CompoundTag) value;
				if (!pending.contains("process", Tag.TAG_INT)) throw new IllegalArgumentException("Invalid pending process type");
				int process = pending.getInt("process");
				if (process < 0 || process >= recipeCompleters.length || seen.get(process))
					throw new IllegalArgumentException("Invalid or duplicate pending process");
				seen.set(process);
			}
			for (Tag value : pendingList) {
				var pending = (CompoundTag) value;
				int process = pending.getInt("process");
				recipeCompleters[process].loadCommittedPending(pending, provider);
				if (!nbt.contains(NBT_PAID_WORK) && pbProcessingTime[process] > 0
						&& pbOperatingTicks[process] >= pbProcessingTime[process]) {
					pbOperatingTicks[process] = 0;
					restoredLegacyProgress[process] = false;
				}
			}
		} catch (RuntimeException invalid) {
			invalidCommittedPending = raw.copy();
		}
	}

	private void savePaidWork(CompoundTag nbt, HolderLookup.Provider provider) {
		// A legacy save derives its input identity from the same inventory. Writing a modern unbound
		// entry before a missing item can be restored would permanently detach that paid progress.
		if (legacyInventoryPending) {
			nbt.remove(NBT_PAID_WORK);
			return;
		}
		if (invalidPaidWork != null) {
			nbt.put(NBT_PAID_WORK, invalidPaidWork.copy());
			return;
		}
		CompoundTag root = new CompoundTag();
		root.putInt("version", 2);
		ListTag entries = new ListTag();
		for (int process = 0; process < paidWork.length; process++) {
			CompoundTag entry;
			if (paidWork[process] != null) {
				entry = paidWork[process].save(provider);
			} else if (restoredLegacyProgress[process]) {
				entry = new CompoundTag();
				entry.putBoolean("legacy", true);
				if (!legacyInputs[process].isEmpty()) entry.put("input", legacyInputs[process].save(new CompoundTag()));
			} else continue;
			entry.putInt("process", process);
			if (resumePaidCycle[process]) entry.putBoolean("resume_cycle", true);
			entries.add(entry);
		}
		root.put("entries", entries);
		root.put("paused", pausedWork.save());
		nbt.put(NBT_PAID_WORK, root);
	}

	private void loadPaidWork(CompoundTag nbt, HolderLookup.Provider provider) {
		Arrays.fill(paidWork, null);
		Arrays.fill(restoredLegacyProgress, false);
		Arrays.fill(legacyInputs, ItemStack.EMPTY);
		Arrays.fill(resumePaidCycle, false);
		pausedWork.clear();
		invalidPaidWork = null;
		Tag raw = nbt.get(NBT_PAID_WORK);
		legacyInventoryPending = raw == null && MachineInventoryNbt.blocked(context);
		if (raw == null) {
			for (int process = 0; process < paidWork.length; process++) {
				if (pbOperatingTicks[process] <= 0) continue;
				restoredLegacyProgress[process] = true;
				ItemStack input = context.inputSlot(process).getStack();
				if (!input.isEmpty()) {
					legacyInputs[process] = input.copyWithCount(1);
					pausedWork.restoreReservation(process, null, legacyInputs[process], provider);
				}
			}
			return;
		}
		try {
			if (!(raw instanceof CompoundTag root)
					|| !java.util.Set.of("version", "entries", "paused").containsAll(root.getAllKeys())
					|| !root.contains("version", Tag.TAG_INT)
					|| root.getInt("version") != 1 && root.getInt("version") != 2
					|| root.getInt("version") == 1 && root.contains("paused")
					|| root.getInt("version") == 2 && !root.contains("paused", Tag.TAG_LIST)
					|| !(root.get("entries") instanceof ListTag entries)
					|| !entries.isEmpty() && entries.getElementType() != Tag.TAG_COMPOUND)
				throw new IllegalArgumentException("Invalid paid work collection");
			pausedWork.load(root.get("paused"), provider);
			var seen = new java.util.BitSet(paidWork.length);
			for (Tag value : entries) {
				CompoundTag entry = ((CompoundTag) value).copy();
				if (!entry.contains("process", Tag.TAG_INT)) throw new IllegalArgumentException("Missing work process");
				int process = entry.getInt("process");
				if (process < 0 || process >= paidWork.length || seen.get(process))
					throw new IllegalArgumentException("Invalid or duplicate work process");
				seen.set(process);
				if (entry.contains("resume_cycle")) {
					if (root.getInt("version") != 2 || !entry.contains("resume_cycle", Tag.TAG_BYTE)
							|| !entry.getBoolean("resume_cycle")) {
						throw new IllegalArgumentException("Invalid resumed paid cycle");
					}
					resumePaidCycle[process] = true;
					entry.remove("resume_cycle");
				}
				if (entry.contains("legacy")) {
					if (!java.util.Set.of("legacy", "process", "input").containsAll(entry.getAllKeys())
							|| !entry.contains("legacy", Tag.TAG_BYTE) || !entry.getBoolean("legacy"))
						throw new IllegalArgumentException("Invalid legacy work");
					restoredLegacyProgress[process] = true;
					if (entry.contains("input")) {
						if (!entry.contains("input", Tag.TAG_COMPOUND)) throw new IllegalArgumentException("Invalid legacy input");
						legacyInputs[process] = ForgeNbt.readItem(entry.getCompound("input")).orElseThrow();
						if (legacyInputs[process].getCount() != 1) throw new IllegalArgumentException("Invalid legacy input count");
					}
				} else paidWork[process] = PbRecipeProcessorStateHelper.PaidWork.load(entry, provider);
				pausedWork.restoreReservation(process, paidWork[process], legacyInputs[process], provider);
			}
		} catch (RuntimeException invalid) {
			invalidPaidWork = raw.copy();
		}
	}

}
