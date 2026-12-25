package com.ayoshiko.productivebeesgenesis.mek;

import com.ayoshiko.productivebeesgenesis.MyriadCreationsEventHandler;
import com.ayoshiko.productivebeesgenesis.apiary.CentrifugeUpgradeData;
import com.ayoshiko.productivebeesgenesis.apiary.CentrifugeUpgradeDataHelper;
import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2FluidPusher;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2InputFilter;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2InputPuller;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2IntegrationLoader;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2OutputPusher;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2OutputStateHolder;
import com.ayoshiko.productivebeesgenesis.mek.ae2.IAe2InputHost;
import com.ayoshiko.productivebeesgenesis.mek.ae2.IAe2OutputHostBase;
import com.ayoshiko.productivebeesgenesis.mek.ae2.MekAe2LifecycleHandler;
import com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankHolder;
import com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankNbtCodec;
import com.ayoshiko.productivebeesgenesis.resource.ResourceCentrifugeProcessor;
import com.ayoshiko.productivebeesgenesis.resource.ResourceInputAdmission;
import com.ayoshiko.productivebeesgenesis.resource.ResourceRuntime;
import com.ayoshiko.productivebeesgenesis.util.DevLog;
import com.ayoshiko.productivebeesgenesis.util.InputOutputCompatibilityCache;
import com.ayoshiko.productivebeesgenesis.util.InputValidationCache;
import com.ayoshiko.productivebeesgenesis.util.LogThrottle;
import com.ayoshiko.productivebeesgenesis.util.SaturatingMath;
import mekanism.api.energy.IEnergyContainer;
import mekanism.api.fluid.IExtendedFluidTank;
import mekanism.api.inventory.IInventorySlot;
import mekanism.api.recipes.ItemStackToItemStackRecipe;
import mekanism.api.recipes.cache.CachedRecipe;
import mekanism.api.recipes.inputs.IInputHandler;
import mekanism.api.recipes.outputs.IOutputHandler;
import mekanism.common.attachments.containers.ContainerType;
import mekanism.common.attachments.containers.fluid.AttachedFluids;
import mekanism.common.capabilities.energy.MachineEnergyContainer;
import mekanism.common.capabilities.holder.fluid.IFluidTankHolder;
import mekanism.common.inventory.container.MekanismContainer;
import mekanism.common.inventory.container.sync.SyncableBoolean;
import mekanism.common.inventory.container.sync.SyncableInt;
import mekanism.common.inventory.slot.EnergyInventorySlot;
import mekanism.common.recipe.IMekanismRecipeTypeProvider;
import mekanism.common.recipe.lookup.cache.InputRecipeCache.SingleItem;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.component.ITileComponent;
import mekanism.common.tile.interfaces.IRedstoneControl.RedstoneControl;
import mekanism.common.upgrade.IUpgradeData;
import mekanism.common.util.MekanismUtils;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.ObjIntConsumer;
import java.util.function.Supplier;

/**
	 * 离心机工厂公共逻辑静态工具类
	 * <br/>
	 * 封装三个工厂（{@link AbstractMekCentrifugeFactory}、
	 * {@link TileEntityExtraMekCentrifugeFactory}、
	 * {@link TileEntityEMExtraMekCentrifugeFactory}）的公共方法实现，
	 * 消除因 Java 单继承限制导致的代码重复。
	 * <p>
	 * 与 {@link MekCentrifugeFactoryHelper} 的分工：Helper 侧重配方查找和 IO 配置，
	 * 本类侧重 NBT 序列化、配置卡数据、AE2 生命周期、容器同步等横切逻辑。
	 *
	 * @author ayoshiko
	 * @since Task 23
	 */
public final class CentrifugeFactoryCommonLogic {

	private CentrifugeFactoryCommonLogic() {
	}

	// ===== 输入校验 =====

	/** 校验输入物品是否有效（同时查找 SMELTING 和 PB 配方），带缓存 */
	public static boolean isItemValidForSlot(@Nullable Level level, @NotNull ItemStack stack,
			@NotNull InputValidationCache cache, @NotNull PbRecipeProcessor pbProcessor,
			@NotNull IMekanismRecipeTypeProvider<SingleRecipeInput, ItemStackToItemStackRecipe,
					SingleItem<ItemStackToItemStackRecipe>> recipeType, boolean allowSmelting) {
		if (level == null) return false;
		if (pbProcessor.acceptsResourceInput(stack)) {
			return pbProcessor.allowsNewResourceInput(stack) || pbProcessor.hasRetainedInput(stack);
		}
		return isOrdinaryInputValid(level, stack, cache, pbProcessor, recipeType, allowSmelting);
	}

	/** 一次槽准入只分类一次；规划探测与实际插入各自调用，不能沿用上次权限或输出判断。 */
	public static boolean isItemValidForInsertion(@NotNull BlockEntity host, @NotNull ItemStack stack,
			@NotNull IInventorySlot outputSlot, @Nullable IInventorySlot secondaryOutputSlot,
			@Nullable IInventorySlot tertiaryOutputSlot, @NotNull InputValidationCache validationCache,
			@NotNull InputOutputCompatibilityCache outputCache, @NotNull PbRecipeProcessor pbProcessor,
			@NotNull IMekanismRecipeTypeProvider<SingleRecipeInput, ItemStackToItemStackRecipe,
					SingleItem<ItemStackToItemStackRecipe>> recipeType, boolean allowSmelting,
			@NotNull BooleanSupplier superChecker) {
		Level level = host.getLevel();
		if (level == null) return false;
		if (level instanceof ServerLevel serverLevel) {
			var resolved = ResourceRuntime.resolveCentrifugeInput(serverLevel.getServer(), stack);
			if (resolved.admission() != ResourceRuntime.CentrifugeAdmission.UNMANAGED
					|| ResourceCentrifugeProcessor.hasPendingInput(host, stack)) {
				return ResourceInputAdmission.allows(host, resolved) || pbProcessor.hasRetainedInput(stack);
			}
		}
		return isOrdinaryInputValid(level, stack, validationCache, pbProcessor, recipeType, allowSmelting)
				&& ordinaryInputProducesOutput(level, stack, outputSlot, secondaryOutputSlot, tertiaryOutputSlot,
						outputCache, pbProcessor, superChecker);
	}

	private static boolean isOrdinaryInputValid(@NotNull Level level, @NotNull ItemStack stack,
			@NotNull InputValidationCache cache, @NotNull PbRecipeProcessor pbProcessor,
			@NotNull IMekanismRecipeTypeProvider<SingleRecipeInput, ItemStackToItemStackRecipe,
					SingleItem<ItemStackToItemStackRecipe>> recipeType, boolean allowSmelting) {
		// Clear cached validation when the smelting-compat switch changes (O(1) flag compare per probe)
		cache.setSmeltingAllowed(allowSmelting);
		return cache.getResult(level, stack,
				() -> MekCentrifugeFactoryHelper.getInputValidationResult(recipeType, level, stack, pbProcessor,
					allowSmelting)).valid() || pbProcessor.hasRetainedInput(stack);
	}

	/** 检查输入是否产出指定输出（支持 PB 配方回退），带缓存 */
	public static boolean inputProducesOutput(@Nullable Level level, @NotNull ItemStack fallbackInput,
			@NotNull IInventorySlot outputSlot, @Nullable IInventorySlot secondaryOutputSlot,
			@NotNull InputOutputCompatibilityCache cache, @NotNull PbRecipeProcessor pbProcessor,
			@NotNull BooleanSupplier superChecker) {
		return inputProducesOutput(level, fallbackInput, outputSlot, secondaryOutputSlot, null, cache,
				pbProcessor, superChecker);
	}

	/** 检查输入是否产出指定输出（含第三物品输出槽）。 */
	public static boolean inputProducesOutput(@Nullable Level level, @NotNull ItemStack fallbackInput,
			@NotNull IInventorySlot outputSlot, @Nullable IInventorySlot secondaryOutputSlot,
			@Nullable IInventorySlot tertiaryOutputSlot,
			@NotNull InputOutputCompatibilityCache cache, @NotNull PbRecipeProcessor pbProcessor,
			@NotNull BooleanSupplier superChecker) {
		if (pbProcessor.acceptsResourceInput(fallbackInput)) return true;
		return ordinaryInputProducesOutput(level, fallbackInput, outputSlot, secondaryOutputSlot, tertiaryOutputSlot,
				cache, pbProcessor, superChecker);
	}

	private static boolean ordinaryInputProducesOutput(@Nullable Level level, @NotNull ItemStack fallbackInput,
			@NotNull IInventorySlot outputSlot, @Nullable IInventorySlot secondaryOutputSlot,
			@Nullable IInventorySlot tertiaryOutputSlot, @NotNull InputOutputCompatibilityCache cache,
			@NotNull PbRecipeProcessor pbProcessor, @NotNull BooleanSupplier superChecker) {
		return cache.get(level, fallbackInput, outputSlot.getStack(),
				secondaryOutputSlot == null ? ItemStack.EMPTY : secondaryOutputSlot.getStack(),
				tertiaryOutputSlot == null ? ItemStack.EMPTY : tertiaryOutputSlot.getStack(),
				() -> superChecker.getAsBoolean()
						|| MekCentrifugeFactoryHelper.checkPbOutputFallback(pbProcessor, fallbackInput, outputSlot,
								secondaryOutputSlot, tertiaryOutputSlot));
	}

	/** 查找配方 — PB 配方存在时返回 null，阻止 SMELTING 管线抢占输入 */
	@Nullable
	public static ItemStackToItemStackRecipe getRecipe(
			@NotNull IInputHandler[] inputHandlers, int cacheIndex,
			@NotNull PbRecipeProcessor pbProcessor,
			@NotNull Function<IInputHandler, ItemStackToItemStackRecipe> findFirstRecipe,
			boolean allowSmelting) {
		if (!allowSmelting) {
			return null;
		}
		ItemStack input = (ItemStack) inputHandlers[cacheIndex].getInput();
		if (pbProcessor.hasResourceWork(cacheIndex) || pbProcessor.acceptsResourceInput(input)) return null;
		if (!input.isEmpty() && (MyriadCreationsEventHandler.isMyriadCreationsItem(input)
				|| pbProcessor.findPbRecipe(input) != null)) {
			return null;
		}
		return findFirstRecipe.apply(inputHandlers[cacheIndex]);
	}

	// ===== 配置卡数据 =====

	/** 写入配置卡数据 — 添加 PB 升级数量和 AE2 per-tile 状态 */
	public static void writeSustainedData(@NotNull CompoundTag data,
			@NotNull FactoryPbUpgradeDelegate pbUpgradeDelegate,
			@NotNull Ae2OutputStateHolder ae2StateHolder) {
		PbConfigCardDataHelper.writePbUpgrades(data, pbUpgradeDelegate.getPbUpgradeCounts(),
				PbConfigCardDataHelper.MachineType.CENTRIFUGE);
		ae2StateHolder.savePerTileState(data);
	}

	/** 从配置卡数据读取 — 恢复 AE2 per-tile 状态 */
	public static void readSustainedData(@NotNull CompoundTag data,
			@NotNull Ae2OutputStateHolder ae2StateHolder) {
		ae2StateHolder.loadPerTileState(data);
	}



	// ===== NBT 序列化 =====

	/** 持久化 PB 进度、升级、AE2 状态和多流体槽（Task 6 orphaned NBT 方案 + Task 10 多流体槽） */
	public static void saveAdditional(@NotNull CompoundTag nbt, @NotNull HolderLookup.Provider provider,
			@NotNull PbRecipeProcessor pbProcessor, @NotNull FactoryPbUpgradeDelegate pbUpgradeDelegate,
			@NotNull MekAe2LifecycleHandler ae2LifecycleHandler, @NotNull IAe2OutputHostBase factory,
			@Nullable IFluidTankHolder fluidOutputHolder, @NotNull Runnable superSave) {
		superSave.run();
		pbProcessor.saveAdditional(nbt, provider);
		pbUpgradeDelegate.save(nbt, provider);
		ae2LifecycleHandler.saveNodeNBT(factory, nbt);
		factory.productivebeesgenesis$getAe2StateHolder().savePerTileState(nbt);
		factory.productivebeesgenesis$getAe2StateHolder().savePendingItems(nbt);
		writeFluidInventory(nbt, provider, factory, fluidOutputHolder);
	}

	/**
	 * 保存自定义数据为 NBT（扳手拆卸持久化，Task 10 多流体槽 + Bug 修复 SINGLE 孤儿 NBT）
	 * <br/>
	 * 修复 HIGH-4: SINGLE 模式孤儿 NBT 也需写出（与 saveAdditional 对称），
	 * 否则扳手拆卸后 SINGLE 模式保留的孤儿多流体槽 NBT 永久丢失。
	 *
	 * @param factory 工厂方块实体（同时实现 IAe2OutputHostBase 和 IMultiFluidTankHost）
	 */
	@NotNull
	public static CompoundTag saveCustomDataForItem(@NotNull HolderLookup.Provider provider,
			@NotNull PbRecipeProcessor pbProcessor, @NotNull FactoryPbUpgradeDelegate pbUpgradeDelegate,
			@NotNull Ae2OutputStateHolder ae2StateHolder,
			@Nullable IFluidTankHolder fluidOutputHolder,
			@NotNull Supplier<BlockEntityType<?>> typeSupplier,
			@NotNull IAe2OutputHostBase factory) {
		CompoundTag nbt = new CompoundTag();
		pbProcessor.saveAdditional(nbt, provider);
		pbUpgradeDelegate.save(nbt, provider);
		ae2StateHolder.savePerTileState(nbt);
		ae2StateHolder.savePendingItems(nbt);
		writeFluidInventory(nbt, provider, factory, fluidOutputHolder);
		BlockEntity.addEntityType(nbt, typeSupplier.get());
		return nbt;
	}

	private static void writeFluidInventory(CompoundTag nbt, HolderLookup.Provider provider,
			IAe2OutputHostBase factory, @Nullable IFluidTankHolder fluidOutputHolder) {
		if (fluidOutputHolder instanceof MultiFluidTankHolder multiHolder) {
			multiHolder.writeToNBT(nbt, provider);
		} else if (factory instanceof IMultiFluidTankHost host) {
			Tag held = host.getOrphanedMultiFluidTanksNbt();
			if (held != null) MultiFluidTankNbtCodec.writeHeldInventory(nbt, held);
		}
	}

	/** 加载 PB 进度、升级、AE2 状态和多流体槽（Task 6 orphaned NBT 检测 + Task 10 多流体槽恢复） */
	public static void loadAdditional(@NotNull CompoundTag nbt, @NotNull HolderLookup.Provider provider,
			@NotNull PbRecipeProcessor pbProcessor, @NotNull FactoryPbUpgradeDelegate pbUpgradeDelegate,
			@NotNull MekAe2LifecycleHandler ae2LifecycleHandler, @NotNull IAe2OutputHostBase factory,
			@Nullable IFluidTankHolder fluidOutputHolder, @NotNull Runnable superLoad) {
		superLoad.run();
		pbProcessor.loadAdditional(nbt, provider);
		pbUpgradeDelegate.load(nbt, provider);
		ae2LifecycleHandler.loadNodeNBT(factory, nbt);
		factory.productivebeesgenesis$getAe2StateHolder().loadPerTileState(nbt);
		factory.productivebeesgenesis$getAe2StateHolder().loadPendingItems(nbt);
		if (factory instanceof IMultiFluidTankHost host) host.setOrphanedMultiFluidTanksNbt(null);
		Tag stored = nbt.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS);
		if (fluidOutputHolder instanceof MultiFluidTankHolder multiHolder) {
			MultiFluidTankNbtCodec.restoreFactory(multiHolder, nbt, provider, OutputCustody.of(factory).blocked());
			if (multiHolder.hasUnresolvedSavedData()) {
				DevLog.warn("fluid_tank", "多罐库存与原生记录无法核对，保留原始数据 pos={}", factory.productivebeesgenesis$getAe2BlockPos());
			}
		} else if (stored != null && factory instanceof IMultiFluidTankHost host
				&& (nbt.contains(MultiFluidTankNbtCodec.CONFLICTING_ATTACHMENT) || !MultiFluidTankNbtCodec.isEmptyInventory(stored))) {
			if (!MultiFluidTankNbtCodec.restoreSingleTank(nbt, provider, host.getFluidTank(0), OutputCustody.of(factory))) {
				host.setOrphanedMultiFluidTanksNbt(MultiFluidTankNbtCodec.snapshot(nbt));
				DevLog.warn("fluid_tank", "单罐无法完整承接多罐库存，保留原始数据 pos={}", factory.productivebeesgenesis$getAe2BlockPos());
			}
		}
		MekCentrifugeEnergyScaling.normalizeCapacity(factory);
	}

	/** 退回单罐保管的机器物品仍携带原物理罐，避免首罐附件覆盖以后扩容时恢复的总量。 */
	public static <T extends BlockEntity & IMultiFluidTankHost> void collectHeldFluids(T host,
			DataComponentMap.Builder builder) {
		if (!(host.getOrphanedMultiFluidTanksNbt() instanceof CompoundTag held) || host.getLevel() == null) return;
		var item = new ItemStack(host.getBlockState().getBlock());
		int count = ContainerType.FLUID.createNewAttachment(item).containers().size();
		List<FluidStack> layout = MultiFluidTankNbtCodec.packedInventory(held, host.getLevel().registryAccess(),
				host.getFluidTank(0), count, OutputCustody.of(host));
		if (!layout.isEmpty()) builder.set(ContainerType.FLUID.getComponentType(), new AttachedFluids(layout));
	}

	public static <T extends BlockEntity & IMultiFluidTankHost> boolean applyPackedFluids(T host,
			IFluidTankHolder holder, List<IExtendedFluidTank> tanks, AttachedFluids attached, @Nullable CustomData data) {
		List<FluidStack> fluids = attached.containers();
		if (fluids.isEmpty()) return false;
		boolean singleWithSavedLayout = tanks.size() == 1 && data != null
				&& data.contains(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS);
		boolean conflicting = data != null && data.contains(MultiFluidTankNbtCodec.CONFLICTING_ATTACHMENT);
		boolean held = holder instanceof MultiFluidTankHolder multi && multi.hasUnresolvedSavedData();
		if (tanks.size() == fluids.size() && !singleWithSavedLayout && !conflicting && !held && !OutputCustody.of(host).blocked()) {
			return false;
		}
		return MultiFluidTankNbtCodec.applyPackedInventory(host, holder, tanks, fluids,
				data == null ? new CompoundTag() : data.copyTag(), host.getLevel().registryAccess());
	}

	// ===== 容器同步 =====

	/** 添加容器追踪器 — 含 AE2 输入过滤模式同步（原版工厂专用，比基础追踪器多 1 个 DataSlot） */
	public static void addContainerTrackersWithFilter(@NotNull MekanismContainer container,
			@NotNull PbRecipeProcessor pbProcessor, @NotNull FactoryPbUpgradeDelegate pbUpgradeDelegate,
			@NotNull Ae2OutputStateHolder ae2StateHolder, @NotNull Runnable superTracker) {
		superTracker.run();
		pbProcessor.addContainerTrackers(container);
		pbUpgradeDelegate.addContainerTrackers(container);
		addAe2StateTrackers(container, ae2StateHolder);
		// per-tile AE2 输入过滤模式同步（ordinal：0=DISABLED, 1=WHITELIST, 2=BLACKLIST）
		// AE2 未安装时不注册：GUI 打开时 initMenu→broadcastChanges 会立即执行 getter（Issue #8）
		if (Ae2IntegrationLoader.isAe2Loaded()) {
			container.track(SyncableInt.create(
					() -> ae2StateHolder.getOrCreateInputFilter().getFilterMode().ordinal(),
					v -> ae2StateHolder.getOrCreateInputFilter().setFilterMode(Ae2InputFilter.FilterMode.values()[v])));
		}
	}

	/** 添加 AE2 per-tile 状态追踪器（输出/输入开关 + NBT 忽略开关） */
	private static void addAe2StateTrackers(@NotNull MekanismContainer container,
			@NotNull Ae2OutputStateHolder ae2StateHolder) {
		container.track(SyncableBoolean.create(ae2StateHolder::isAeItemOutputEnabled,
			ae2StateHolder::setAeItemOutputEnabled));
		container.track(SyncableBoolean.create(ae2StateHolder::isAeFluidOutputEnabled,
			ae2StateHolder::setAeFluidOutputEnabled));
		container.track(SyncableBoolean.create(ae2StateHolder::isAeItemInputEnabled, ae2StateHolder::setAeItemInputEnabled));
		container.track(SyncableBoolean.create(ae2StateHolder::isAeInputNbtIgnore, ae2StateHolder::setAeInputNbtIgnore));
		container.track(SyncableBoolean.create(ae2StateHolder::isSmeltingCompatEnabled,
			ae2StateHolder::setSmeltingCompatEnabled));
		container.track(SyncableBoolean.create(ae2StateHolder::isCentrifugeDirectAeOutputEnabled,
				ae2StateHolder::setCentrifugeDirectAeOutputEnabled));
		// per-tile 产物直通开关（与 AE2 无关，无条件注册保持客户端/服务端 tracker 数量一致）
		container.track(SyncableBoolean.create(ae2StateHolder::isDirectContainerOutputEnabled,
				ae2StateHolder::setDirectContainerOutputEnabled));
	}

	// ===== AE2 生命周期 =====

	/** clearRemoved 回调 — 准备 AE2 节点加载 */
	public static void onClearRemoved(@NotNull MekAe2LifecycleHandler ae2LifecycleHandler,
			@NotNull IAe2OutputHostBase factory, @NotNull Runnable superClear) {
		superClear.run();
		ae2LifecycleHandler.prepareForLoad(factory);
	}

	/** setRemoved 回调 — 销毁 AE2 节点 */
	public static void onSetRemoved(@NotNull MekAe2LifecycleHandler ae2LifecycleHandler,
			@NotNull IAe2OutputHostBase factory, @NotNull Runnable superSetRemoved) {
		superSetRemoved.run();
		if (factory instanceof IFactoryPbDelegateAccess access) {
			access.productivebeesgenesis$getPbProcessor().clearTransientCaches();
		}
		ae2LifecycleHandler.destroyForRemoval(factory);
	}

	/** onChunkUnloaded 回调 — 销毁 AE2 节点（区块卸载） */
	public static void onChunkUnloaded(@NotNull MekAe2LifecycleHandler ae2LifecycleHandler,
			@NotNull IAe2OutputHostBase factory, @NotNull Runnable superChunkUnload) {
		superChunkUnload.run();
		if (factory instanceof IFactoryPbDelegateAccess access) {
			access.productivebeesgenesis$getPbProcessor().clearTransientCaches();
		}
		ae2LifecycleHandler.destroyForChunkUnload(factory);
	}

	// ===== AE2 开关切换 =====

	/** 切换 per-tile AE2 物品输出开关 */
	public static void toggleAeItemOutput(@NotNull Ae2OutputStateHolder ae2StateHolder, @NotNull Runnable markForSave) {
		ae2StateHolder.setAeItemOutputEnabled(!ae2StateHolder.isAeItemOutputEnabled());
		markForSave.run();
	}

	/** 切换 per-tile AE2 流体输出开关 */
	public static void toggleAeFluidOutput(@NotNull Ae2OutputStateHolder ae2StateHolder, @NotNull Runnable markForSave) {
		ae2StateHolder.setAeFluidOutputEnabled(!ae2StateHolder.isAeFluidOutputEnabled());
		markForSave.run();
	}

	/** 切换 per-tile AE2 输入拉取开关 */
	public static void toggleAeItemInput(@NotNull Ae2OutputStateHolder ae2StateHolder, @NotNull Runnable markForSave) {
		ae2StateHolder.toggleAeItemInputEnabled();
		markForSave.run();
	}

	/** 切换 per-tile AE2 输入 NBT 忽略开关 */
	public static void toggleAeInputNbtIgnore(
		@NotNull Ae2OutputStateHolder ae2StateHolder,
		@NotNull Runnable markForSave
	) {
		ae2StateHolder.toggleAeInputNbtIgnore();
		markForSave.run();
	}

	// ===== onUpdateServer 公共后处理 =====

	/** Drains the previous tick's local fluid before a high-parallel factory batch starts. */
	public static void drainAe2FluidsBeforeProcessing(@NotNull IAe2OutputHostBase factory) {
		if (!Ae2IntegrationLoader.isAe2Loaded()) return;
		// LinkageError 兜底：present-but-incompatible AE2 在 Ae2FluidPusher 类链接阶段抛
		// NoClassDefFoundError（属 Error 非 Exception），isAe2Loaded 守卫拦不住，与蜂箱
		// 路径（TileEntityMekApiary.logAe2）和基础机路径保持同一防御深度（Issue #8）。
		try {
			Ae2FluidPusher.pushFluids(factory);
		} catch (Exception | LinkageError e) {
			LogThrottle.error("ae2_factory_drain_fluids",
					"AE2 工厂 drainAe2FluidsBeforeProcessing 异常，降级跳过本 tick: {}", e.toString());
		}
	}

	/** onUpdateServer 后处理 — 推送输出到 AE2 网络并拉取输入（AE2 未加载时短路） */
	public static void pushAe2OutputsAndPullInputs(@NotNull IAe2OutputHostBase factory, int batchMultiplier) {
		// AE2 未加载时整体短路：pushOutputs/pushLocalTankContentsNow 会触发 pusher 类加载，
		// 原守卫位置在两者之后无法拦截（Issue #8 同类问题）
		if (!Ae2IntegrationLoader.isAe2Loaded()) return;
		// LinkageError 兜底：与蜂箱/基础机 AE2 tick 阶段一致，present-but-incompatible AE2
		// 在 pusher/puller 类链接阶段抛 Error，降级为节流日志而非工厂 tick 崩溃。
		try {
			Ae2OutputPusher.pushOutputs(factory);
			// 收尾排空本 batch 写入本地罐的流体：只要罐里有流体就在本刻推走（有就推送），
			// 这里只提供每真实游戏刻一次的采样时机。
			Ae2FluidPusher.pushLocalTankContentsNow(factory);
			if (factory instanceof IAe2InputHost inputHost) {
				Ae2InputPuller.pullInputs(inputHost, batchMultiplier);
			}
		} catch (Exception | LinkageError e) {
			LogThrottle.error("ae2_factory_push_pull",
					"AE2 工厂 pushAe2OutputsAndPullInputs 异常，降级跳过本 tick: {}", e.toString());
		}
	}

	// ===== 升级数据 =====

	/**
	 * 构建升级数据 — 保存离心机工厂完整状态供等级切换时流转
	 * <br/>
	 * Task 5: 传入 fluidOutputHolder 以序列化多流体槽内容,与扳手拆卸/区块存档一致
	 */
	@NotNull
	public static CentrifugeUpgradeData getUpgradeData(
			@NotNull HolderLookup.Provider provider,
			boolean redstone, @NotNull RedstoneControl controlType,
			@NotNull IEnergyContainer energyContainer, int[] progress,
			@NotNull EnergyInventorySlot energySlot,
			@NotNull List<IInventorySlot> inputSlots, @NotNull List<IInventorySlot> outputSlots,
			boolean sorting, @NotNull List<ITileComponent> components,
			@NotNull FactoryPbUpgradeDelegate pbUpgradeDelegate,
			@NotNull Ae2OutputStateHolder ae2StateHolder,
			@Nullable IFluidTankHolder fluidOutputHolder) {
		return CentrifugeUpgradeDataHelper.buildUpgradeData(provider, redstone, controlType,
				energyContainer, progress, energySlot, inputSlots, outputSlots,
				sorting, components, pbUpgradeDelegate, ae2StateHolder, fluidOutputHolder);
	}

	/** 先恢复原生字段，再应用扩展快照；任一步失败都不能当作完整升级继续结算。 */
	public static void parseUpgradeData(@NotNull HolderLookup.Provider provider,
			@NotNull IUpgradeData upgradeData,
			@NotNull FactoryPbUpgradeDelegate pbUpgradeDelegate,
			@NotNull Ae2OutputStateHolder ae2StateHolder,
			@Nullable IFluidTankHolder fluidOutputHolder,
			@Nullable List<IInventorySlot> targetInputSlots,
			@Nullable List<IInventorySlot> targetOutputSlots,
			@Nullable IInventorySlot targetEnergySlot,
			@NotNull Consumer<IUpgradeData> superParse) {
		superParse.accept(upgradeData);
		if (upgradeData instanceof CentrifugeUpgradeData data) {
			CentrifugeUpgradeDataHelper.applyUpgradeData(provider, data, pbUpgradeDelegate, ae2StateHolder,
					fluidOutputHolder, targetInputSlots, targetOutputSlots, targetEnergySlot);
		}
	}

	// ===== CachedRecipe 创建 =====

	/** 创建新的缓存配方 — 1:1 复刻三个工厂的 createNewCachedRecipe 逻辑 */
	@NotNull
	@SuppressWarnings({"rawtypes", "unchecked"})
	public static CachedRecipe<ItemStackToItemStackRecipe> createNewCachedRecipe(
			@NotNull ItemStackToItemStackRecipe recipe, int cacheIndex,
			BooleanSupplier[] recheckAllRecipeErrors,
			IInputHandler[] inputHandlers, IOutputHandler[] outputHandlers,
			@NotNull ObjIntConsumer<Set<CachedRecipe.OperationTracker.RecipeError>> errorsChanged,
			@NotNull BooleanSupplier canFunction,
			@NotNull ObjIntConsumer<Boolean> setActiveState,
			@NotNull BooleanSupplier hasCreativeUpgrade,
			@NotNull MachineEnergyContainer<?> energyContainer,
			@NotNull IntSupplier ticksRequired,
			@NotNull Runnable markForSave,
			@NotNull IntSupplier operationsPerTick,
			int[] progress,
			@Nullable ZeroTickCoalesceState coalesceState, PbRecipeProcessor processor, PbRecipeContext context) {
		// 零耗时合并窗口：CREATIVE 升级下 ticksRequired 为 0，每个配方 tick 就是一个完整周期，
		// 逐刻推进只能每刻跑一次完整计算 + 一次输出槽 insert。把并行上限供应商换成合并窗口，
		// 时间加速批量期间一次调用承担整批（裁剪仍由 Mekanism 原逻辑负责）。
		// 每个 cacheIndex 独立一份，避免多 lane 串用同一窗口。
		ZeroTickCoalesceState coalesce = coalesceState == null
				? new ZeroTickCoalesceState(operationsPerTick) : coalesceState;
		CachedRecipe<ItemStackToItemStackRecipe> configured = new CentrifugeSmeltingCachedRecipe(
				recipe, recheckAllRecipeErrors[cacheIndex], inputHandlers[cacheIndex], outputHandlers[cacheIndex],
				processor, context, cacheIndex, ticks -> progress[cacheIndex] = ticks)
				.setErrorsChanged(errors -> errorsChanged.accept((Set<CachedRecipe.OperationTracker.RecipeError>) errors,
					cacheIndex))
				.setCanHolderFunction(() -> processor.canProcessSmeltingLane(cacheIndex) && canFunction.getAsBoolean())
				.setActive(active -> setActiveState.accept(active, cacheIndex))
				.setEnergyRequirements(() -> MekExtrasUpgradeSemantics.energyPerTick(
						hasCreativeUpgrade.getAsBoolean(), MekCentrifugeEnergyScaling
							.balancedSmeltingEnergyPerTick(energyContainer.getEnergyPerTick())), energyContainer)
				.setRequiredTicks(ticksRequired)
				.setOnFinish(markForSave)
				.setBaselineMaxOperations(coalesce)
				.setOperatingTicksChanged(operatingTicks -> progress[cacheIndex] = operatingTicks);
		if (configured instanceof ICachedRecipeBatchAccel accel) {
			accel.productivebeesgenesis$enableMarginalEnergyPricing();
			accel.productivebeesgenesis$bindZeroTickCoalesce(coalesce);
		}
		return configured;
	}

	// ===== PB 上下文计算 =====

	public static int parallelOperations(int operations, int productivityParallel, int maximumOperations) {
		int base = Math.max(1, operations);
		if (maximumOperations > 0) {
			base = Math.min(base, maximumOperations);
		}
		return SaturatingMath.saturatingToInt(
				SaturatingMath.saturatingMultiply(base, Math.max(1, productivityParallel)));
	}

	/** 计算每刻操作数 — STACK 升级提供 2^stackUpgrades 倍并行 */
	public static int operationsPerTick(@NotNull TileEntityMekanism tile, int baseTicksRequired) {
		int maxOps = 1;
		int stackUpgrades = MekUpgradeSupport.getStackUpgrades(tile);
		if (stackUpgrades > 0) {
			// Saturate instead of int-shifting: CUSTOM profiles may allow 32 levels.
			maxOps = SaturatingMath.saturatingPowerOfTwo(stackUpgrades);
		}
		int speedAdjustedOps = MekanismUtils.getOperationsPerTick(tile, baseTicksRequired, maxOps);
		return MekExtrasUpgradeSemantics.operationsPerTick(
				MekUpgradeSupport.hasCreativeUpgrade(tile), maxOps, speedAdjustedOps);
	}

	/**
	 * 同上，但按游戏刻记忆化。
	 * <br/>
	 * CachedRecipe 把本方法作为 {@code baselineMaxOperations} 供应商持有，
	 * 每次完整配方计算都会调用；JDTE 1024 倍加速下每真实刻被调用上千次
	 * （spark XnLugba3Cw 里 operationsPerTick 自耗 776ms / 2.59%，为本模组最大热点）。
	 * 升级数量一刻内恒定，故按 gameTick 缓存无语义损失。
	 */
	public static int operationsPerTick(@NotNull TileEntityMekanism tile, int baseTicksRequired,
			@NotNull OperationsPerTickCache cache) {
		Level level = tile.getLevel();
		long gameTick = level == null ? Long.MIN_VALUE : level.getGameTime();
		return cache.get(gameTick, () -> operationsPerTick(tile, baseTicksRequired));
	}

	/**
	 * 计算基础刻数。CREATIVE 返回 0；其他情况应用 SPEED/PB 时间倍率。
	 * <br/>
	 * 修复 SPEED 双重应用：timeMultiplier 已包含 SPEED 升级影响（见
	 * {@link MekCentrifugePbUpgradeHandler#getMekSpeedTimeMultiplier}），不再调用
	 * {@link MekanismUtils#getTicks}（其内部也会应用 SPEED 升级），否则 8 级 SPEED 实际加速 100 倍。
	 * 与基础离心机 {@link MekCentrifugeUpgradeOps#calcTicksForBase} 和蜂箱公式对齐，只应用一次 SPEED。
	 */
	public static int getTicksForBase(@NotNull TileEntityMekanism tile,
			int baseTime, @NotNull FactoryPbUpgradeDelegate pbUpgradeDelegate) {
		return MekExtrasUpgradeSemantics.processingTicks(MekUpgradeSupport.hasCreativeUpgrade(tile),
				baseTime, pbUpgradeDelegate.getTimeMultiplier());
	}

	/** 计算生产力修正 — 基于 PB 升级的生产力倍率 */
	public static int productivityModifier(@NotNull FactoryPbUpgradeDelegate pbUpgradeDelegate) {
		return Math.max(1, (int) Math.floor(pbUpgradeDelegate.getProductivityMultiplier()));
	}
}
