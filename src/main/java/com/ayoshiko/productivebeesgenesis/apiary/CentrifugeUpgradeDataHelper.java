package com.ayoshiko.productivebeesgenesis.apiary;

import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.ICentrifugePbUpgradeAccess;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeNbtKeys;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugePbUpgradeHandler;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2InputFilter;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2IntegrationLoader;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2OutputStateHolder;
import com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankHolder;
import com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankNbtCodec;
import com.ayoshiko.productivebeesgenesis.mixin.accessor.BasicInventorySlotAccessor;
import com.ayoshiko.productivebeesgenesis.util.ForgeFluidStacks;
import mekanism.api.DataHandlerUtils;
import mekanism.api.NBTConstants;
import mekanism.api.energy.IEnergyContainer;
import mekanism.api.fluid.IExtendedFluidTank;
import mekanism.api.inventory.IInventorySlot;
import mekanism.common.capabilities.holder.fluid.IFluidTankHolder;
import mekanism.common.inventory.slot.EnergyInventorySlot;
import mekanism.common.tile.component.ITileComponent;
import mekanism.common.tile.interfaces.IRedstoneControl.RedstoneControl;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
	 * 离心机工厂升级数据构建/应用工具类
	 * <br/>
	 * 将 {@link com.ayoshiko.productivebeesgenesis.mek.AbstractMekCentrifugeFactory} 中
	 * getUpgradeData/parseUpgradeData 的 PB 升级 + AE2 per-tile 状态保存/恢复逻辑提取为静态方法，
	 * 供三个工厂体系（原版/ME/EME）复用，消除因 Java 单继承限制导致的逻辑重复。
	 * <p>
	 * 设计原则：
	 * <ul>
	 *   <li>单一职责：仅处理升级数据的构建与应用，不涉及 tick 处理或槽位管理</li>
	 *   <li>开闭原则：通过参数传入委托和状态持有者，不依赖具体工厂类</li>
	 *   <li>依赖倒置：参数类型使用 {@link com.ayoshiko.productivebeesgenesis.mek.ICentrifugePbUpgradeAccess}
	 *       和 {@link Ae2OutputStateHolder}，而非具体工厂类</li>
	 * </ul>
	 * <p>
	 * 线程安全：所有方法仅在服务端主线程的升级流程中调用，无需额外同步。
	 *
	 * @since Task 22
	 */
public final class CentrifugeUpgradeDataHelper {

	/** 与过滤模型一致的排他索引上限，防止损坏的旧升级数据触发无界扩容。 */
	private static final int MAX_FILTER_INDEX = 1024;

	private CentrifugeUpgradeDataHelper() {
	}

	/** 安装器已求出目标状态后调用；目标只构造容量，不挂世界或加载生命周期。 */
	public static boolean canInstallTier(net.minecraft.world.level.block.entity.BlockEntity source,
			net.minecraft.world.level.block.state.BlockState targetState) {
		if (source instanceof TileEntityMekApiary apiary) {
			return targetState.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block
					&& block.newBlockEntity(source.getBlockPos(), targetState) instanceof TileEntityMekApiary target
					&& ApiaryUpgradeOutput.fits(apiary, target);
		}
		if (!(source instanceof com.ayoshiko.productivebeesgenesis.mek.IMekCentrifugeTile machine)) return true;
		if (!machine.productivebeesgenesis$canUpgradeProduction()) return false;
		if (!(source instanceof com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext sourceContext)
				|| !(targetState.getBlock() instanceof net.minecraft.world.level.block.EntityBlock entityBlock)) return false;
		var target = entityBlock.newBlockEntity(source.getBlockPos(), targetState);
		if (!(target instanceof com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext targetContext)
				|| targetContext.processes() < sourceContext.processes()) return false;
		List<IExtendedFluidTank> sourceTanks = source instanceof com.ayoshiko.productivebeesgenesis.mek.IMultiFluidTankHost multi
				? multi.getFluidTanks() : List.of(sourceContext.fluidOutputTank());
		List<IExtendedFluidTank> targetTanks = target instanceof com.ayoshiko.productivebeesgenesis.mek.IMultiFluidTankHost multi
				? multi.getFluidTanks() : List.of(targetContext.fluidOutputTank());
		List<FluidStack> fluids = new ArrayList<>(sourceTanks.size());
		List<Integer> positions = new ArrayList<>();
		for (int i = 0; i < sourceTanks.size(); i++) {
			IExtendedFluidTank tank = sourceTanks.get(i);
			if (tank.isEmpty()) continue;
			fluids.add(tank.getFluid().copy());
			positions.add(i);
		}
		try {
			FluidStack[] layout = MultiFluidTankNbtCodec.plan(fluids, targetTanks, positions);
			OutputCustody custody = OutputCustody.of(source);
			for (int i = 0; i < sourceTanks.size(); i++) {
				if (!custody.hasLocalFluidRequest(i) && !custody.localOutputBlocked()) continue;
				if (i >= layout.length || !ForgeFluidStacks.matches(layout[i], sourceTanks.get(i).getFluid())) return false;
			}
			return true;
		} catch (IllegalArgumentException insufficientCapacity) {
			return false;
		}
	}


	/**
	 * 构建离心机工厂升级数据 — 保存完整状态供 ItemTierInstaller 升级时流转
	 * <br/>
	 * 标准字段（能量/进度/槽位/组件/排序）由 {@link CentrifugeUpgradeData} 父类
	 * {@link mekanism.common.upgrade.MachineUpgradeData} 承载，
	 * 额外字段（PB 升级/AE2 设置）由 {@link CentrifugeUpgradeData} 扩展。
	 * <p>
	 * 当前安装器无条件保存统一配置快照，旧字段仅供没有快照的历史数据回退。
	 *
	 * @param provider           注册表访问器
	 * @param redstone           红石控制状态
	 * @param controlType        红石控制模式
	 * @param energyContainer    能量容器
	 * @param progress           进度数组（工厂为多进程）
	 * @param energySlot         能量槽（含物品内容）
	 * @param inputSlots         输入槽列表
	 * @param outputSlots        输出槽列表
	 * @param sorting            排序开关状态
	 * @param components         组件列表
	 * @param pbUpgradeAccess    PB 升级访问接口（提供升级数量映射与槽位，基础机/工厂机均适用）
	 * @param ae2StateHolder     AE2 状态持有者（提供 per-tile 设置）
	 * @param fluidOutputHolder  Task 5: 流体输出槽持有者（MultiFluidTankHolder 时序列化多槽内容）
	 * @return 包含完整离心机工厂状态的升级数据
	 */
	public static CentrifugeUpgradeData buildUpgradeData(
			HolderLookup.Provider provider,
			boolean redstone, RedstoneControl controlType,
			IEnergyContainer energyContainer, int[] progress,
			EnergyInventorySlot energySlot,
			List<IInventorySlot> inputSlots, List<IInventorySlot> outputSlots,
			boolean sorting, List<ITileComponent> components,
			ICentrifugePbUpgradeAccess pbUpgradeAccess,
			Ae2OutputStateHolder ae2StateHolder,
			IFluidTankHolder fluidOutputHolder) {

		// PB 升级数量映射（键为 PbUpgradeType.name()，避免枚举硬依赖）
		Map<String, Integer> pbUpgrades = new HashMap<>();
		for (Map.Entry<PbUpgradeType, Integer> entry : pbUpgradeAccess.getPbUpgradeCounts().entrySet()) {
			if (entry.getValue() > 0) {
				pbUpgrades.put(entry.getKey().name(), entry.getValue());
			}
		}

		// PB 升级输入/输出槽内容（保存槽内待安装/已卸载的升级物品，防止升级时丢失）
		CompoundTag pbUpgradeInputNbt = pbUpgradeAccess.getPbUpgradeInputSlot().serializeNBT();
		CompoundTag pbUpgradeOutputNbt = pbUpgradeAccess.getPbUpgradeOutputSlot().serializeNBT();

		// AE2 per-tile 设置（AE2 未加载时使用默认值 false/0/空，与 ApiaryUpgradeData 模式一致）
		boolean aeLoaded = Ae2IntegrationLoader.isAe2Loaded();
		boolean aeItemInputEnabled = aeLoaded && ae2StateHolder.isAeItemInputEnabled();
		boolean aeInputNbtIgnore = aeLoaded && ae2StateHolder.isAeInputNbtIgnore();
		boolean aeItemOutputEnabled = aeLoaded && ae2StateHolder.isAeItemOutputEnabled();
		boolean aeFluidOutputEnabled = aeLoaded && ae2StateHolder.isAeFluidOutputEnabled();
		// smelting compat does not depend on AE2: always preserve the per-tile switch
		boolean smeltingCompatEnabled = ae2StateHolder.isSmeltingCompatEnabled();
		boolean centrifugeDirectAeOutputEnabled = aeLoaded
				&& ae2StateHolder.isCentrifugeDirectAeOutputEnabled();
		// 产物直通与 AE2 无关（写相邻容器能力），无条件保留 per-tile 开关
		boolean directContainerOutputEnabled = ae2StateHolder.isDirectContainerOutputEnabled();
		int aeInputFilterMode = 0;
		Map<Integer, String> aeInputFilterEntries = new HashMap<>();
		Map<Integer, Long> aeInputFilterAmounts = new HashMap<>();
		Map<Integer, Boolean> aeInputFilterUnlimited = new HashMap<>();
		CompoundTag aeInputFilterNbt = null;
		boolean preciseMode = false;
		if (aeLoaded) {
			Ae2InputFilter filter = ae2StateHolder.getOrCreateInputFilter();
			aeInputFilterNbt = new CompoundTag();
			filter.save(aeInputFilterNbt);
			aeInputFilterMode = filter.getFilterMode().ordinal();
			preciseMode = filter.isPreciseMode();
			// V15: 使用 getNonEmptyEntries() 获取带位置索引的条目（保留位置固定语义）
			for (Ae2InputFilter.IndexedEntry ie : filter.getNonEmptyEntries()) {
				aeInputFilterEntries.put(ie.index(), ie.entry());
				// 修复：同步保存直连条目的拉取配额与无限提供标志（否则升级后配额回退默认 64）
				aeInputFilterAmounts.put(ie.index(), filter.getDirectAmountAt(ie.index()));
				aeInputFilterUnlimited.put(ie.index(), filter.isDirectUnlimitedAt(ie.index()));
			}
		}

		// Task 5: 多流体槽 NBT 序列化 — 等级升级持久化与扳手拆卸/区块存档一致
		// v13: 基础离心机单流体槽也序列化(复用 multiFluidTanksNbt 字段),修复升级为工厂时流体丢失
		CompoundTag multiFluidTanksNbt = null;
		if (fluidOutputHolder instanceof MultiFluidTankHolder multiHolder) {
			CompoundTag nbtRoot = new CompoundTag();
			multiHolder.writeToNBT(nbtRoot, provider);
			// 自定义列表跳过空罐。原生快照保留物理罐号，回执必须在同一位置核销。
			if (!multiHolder.hasUnresolvedSavedData()) {
				nbtRoot.put(NBTConstants.FLUID_TANKS, DataHandlerUtils.writeContainers(multiHolder.getTanks()).copy());
			}
			multiFluidTanksNbt = nbtRoot;
		} else if (fluidOutputHolder != null) {
			// v13: 基础离心机单流体槽序列化 — 复用 multiFluidTanksNbt 字段
			// 构造单 entry 的 ListTag NBT,与 MultiFluidTankHolder 格式兼容,供工厂 readFromNBT 恢复
			List<IExtendedFluidTank> tanks = fluidOutputHolder.getTanks(null);
			if (tanks != null && !tanks.isEmpty()) {
				FluidStack fluid = tanks.get(0).getFluid();
				if (!fluid.isEmpty()) {
					multiFluidTanksNbt = serializeSingleFluidTank(fluid, provider);
				}
			}
		}

		// 模块 3 Bug 2: 深拷贝输出槽/输入槽/能量槽物品，独立于父类引用列表
		// 原理：getUpgradeData 调用 buildUpgradeData 后会清空旧方块槽位（saveAllItemsForDrop），
		// 父类 outputSlots/inputSlots/energySlot 引用指向空栈，applyUpgradeData 必须从深拷贝恢复。
		// O(N) 复杂度可接受（N=输出槽+输入槽数量，基础机 4 个，工厂 2×processes+1 个）
		List<ItemStack> outputItems = new ArrayList<>(outputSlots.size());
		for (IInventorySlot slot : outputSlots) {
			outputItems.add(slot.getStack().copy());
		}
		List<ItemStack> inputItems = new ArrayList<>(inputSlots.size());
		for (IInventorySlot slot : inputSlots) {
			inputItems.add(slot.getStack().copy());
		}
		ItemStack energyItem = energySlot.getStack().copy();

		// smelt 输入标签过滤：本身不依赖 AE2 类，故无条件保存（与 smeltingCompatEnabled 同理）。
		// save 在表达式为空时不写任何键，此时置 null 以省掉一个空子标签。
		CompoundTag aeTagFilterNbt = new CompoundTag();
		ae2StateHolder.getAeTagFilter().save(aeTagFilterNbt);
		if (aeTagFilterNbt.isEmpty()) aeTagFilterNbt = null;

		CentrifugeUpgradeData data = new CentrifugeUpgradeData(provider, redstone, controlType,
				energyContainer, progress, energySlot, inputSlots, outputSlots,
				sorting, components,
				pbUpgrades,
				pbUpgradeInputNbt, pbUpgradeOutputNbt,
				aeItemInputEnabled, aeInputNbtIgnore,
				aeInputFilterMode, aeInputFilterEntries, aeInputFilterAmounts, aeInputFilterUnlimited, preciseMode,
				aeItemOutputEnabled, aeFluidOutputEnabled,
				smeltingCompatEnabled, centrifugeDirectAeOutputEnabled,
				directContainerOutputEnabled,
				multiFluidTanksNbt,
				outputItems,
				inputItems,
				energyItem,
				aeInputFilterNbt,
				aeTagFilterNbt);
		data.aePerTileState = new CompoundTag();
		ae2StateHolder.savePerTileState(data.aePerTileState);
		data.aePendingState = new CompoundTag();
		ae2StateHolder.savePendingItems(data.aePendingState);
		return data;
	}

	/**
	 * 序列化单流体槽为兼容 MultiFluidTankHolder 格式的 NBT
	 * <br/>
	 * v13: 基础离心机升级为工厂时,单流体槽内容需持久化到 multiFluidTanksNbt 字段。
	 * 构造单 entry 的 ListTag,与 {@link com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankNbtCodec#writeToNBT}
	 * 输出格式一致，并明确保存单槽 count，使工厂的
	 * {@link com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankHolder#readFromNBT}
	 * 能直接读取并注入到首个槽位。
	 *
	 * @param fluid    非空流体栈
	 * @param provider 注册表访问器(FluidStack.save 需要)
	 * @return 兼容 multiFluidTanksNbt 格式的 NBT
	 */
	private static CompoundTag serializeSingleFluidTank(
		@NotNull FluidStack fluid,
		@NotNull HolderLookup.Provider provider
	) {
		CompoundTag root = new CompoundTag();
		CompoundTag multiRoot = new CompoundTag();
		multiRoot.putInt("count", 1);
		ListTag tanksList = new ListTag();
		CompoundTag entry = new CompoundTag();
		entry.put("fluidStack", fluid.writeToNBT(new CompoundTag()).copy());
		tanksList.add(entry);
		multiRoot.put("tanks", tanksList);
		root.put(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS, multiRoot);
		return root;
	}

	/**
	 * 应用离心机工厂升级数据 — 恢复 PB 升级和 AE2 per-tile 设置
	 * <br/>
	 * 调用方需先通过父类 {@code super.parseUpgradeData} 恢复标准字段
	 * （能量/进度/槽位/组件/排序），本方法仅恢复扩展字段。
	 * <p>
	 * null 守卫：
	 * <ul>
	 *   <li>AE2 未加载时跳过 AE2 相关恢复，新方块使用默认值</li>
	 *   <li>PB 升级映射为空或 null 时跳过 PB 恢复</li>
	 * </ul>
	 * <p>
	 * 模块 3 Bug 2：追加从深拷贝字段恢复输出槽/输入槽/能量槽物品。
	 * 由于 super.parseUpgradeData 通过父类引用列表读取槽位内容，
	 * 而 getUpgradeData 调用 saveAllItemsForDrop 已清空旧方块槽位，
	 * 引用指向空栈，必须从深拷贝恢复。
	 * 向后兼容：深拷贝字段为 null 时跳过（旧升级数据，由 super.parseUpgradeData 引用路径处理）。
	 *
	 * @param provider           注册表访问器
	 * @param data               离心机工厂升级数据
	 * @param pbUpgradeAccess    PB 升级访问接口（接收升级数量恢复，基础机/工厂机均适用）
	 * @param ae2StateHolder     AE2 状态持有者（接收 per-tile 设置恢复）
	 * @param fluidOutputHolder  Task 5: 流体输出槽持有者（MultiFluidTankHolder 时恢复多槽内容）
	 * @param targetInputSlots   模块 3 Bug 2: 新方块输入槽列表（用于深拷贝恢复，null 时跳过）
	 * @param targetOutputSlots  模块 3 Bug 2: 新方块输出槽列表（用于深拷贝恢复，null 时跳过）
	 * @param targetEnergySlot   模块 3 Bug 2: 新方块能量槽（用于深拷贝恢复，null 时跳过）
	 */
	public static void applyUpgradeData(
			HolderLookup.Provider provider,
			CentrifugeUpgradeData data,
			ICentrifugePbUpgradeAccess pbUpgradeAccess,
			Ae2OutputStateHolder ae2StateHolder,
			IFluidTankHolder fluidOutputHolder,
			@Nullable List<IInventorySlot> targetInputSlots,
			@Nullable List<IInventorySlot> targetOutputSlots,
			@Nullable IInventorySlot targetEnergySlot) {

		// 恢复 PB 升级输入/输出槽内容（防止升级时槽内物品丢失，null 守卫）。
		// PB 升级数量按 NBT 原样恢复；当前配置上限仅限制后续安装。
		if (data.pbUpgradeInputNbt != null) {
			pbUpgradeAccess.getPbUpgradeInputSlot().deserializeNBT(data.pbUpgradeInputNbt);
		}
		if (data.pbUpgradeOutputNbt != null) {
			pbUpgradeAccess.getPbUpgradeOutputSlot().deserializeNBT(data.pbUpgradeOutputNbt);
		}

		// 恢复 PB 升级数量（null/空守卫）
		if (data.pbUpgrades != null && !data.pbUpgrades.isEmpty()) {
			CompoundTag pbNbt = new CompoundTag();
			CompoundTag countsTag = new CompoundTag();
			for (Map.Entry<String, Integer> entry : data.pbUpgrades.entrySet()) {
				try {
					PbUpgradeType type = PbUpgradeType.valueOf(entry.getKey());
					if (!type.isBuiltin()) {
						countsTag.putInt(type.getId(), entry.getValue());
					}
				} catch (IllegalArgumentException ignored) {
					// 未知升级类型名称，跳过（向前兼容）
				}
			}
			pbNbt.put(MekCentrifugePbUpgradeHandler.NBT_KEY_COUNTS, countsTag);
			// 复用 loadCounts 反序列化路径（原样恢复受支持的升级数量）。
			pbUpgradeAccess.loadCounts(pbNbt);
		}

		// 恢复 AE2 per-tile 设置（AE2 未加载时跳过，新方块使用默认值）
		// Restore per-tile smelting compat (independent of AE2)
		ae2StateHolder.setSmeltingCompatEnabled(data.smeltingCompatEnabled);
		// 产物直通同样不依赖 AE2，无条件恢复（旧升级数据缺省 true 保持既有行为）
		ae2StateHolder.setDirectContainerOutputEnabled(data.directContainerOutputEnabled);
		// smelt 输入标签过滤：同样不依赖 AE2，无条件恢复；无快照即重置为空表达式，
		// 防止新方块沿用自身构造时的默认值之外的残留状态。
		if (data.aeTagFilterNbt != null) {
			ae2StateHolder.getAeTagFilter().load(data.aeTagFilterNbt.copy());
		} else {
			ae2StateHolder.getAeTagFilter().reset();
		}
		if (data.aePerTileState != null) {
			ae2StateHolder.loadPerTileState(data.aePerTileState.copy());
		} else if (Ae2IntegrationLoader.isAe2Loaded()) {
			ae2StateHolder.setCentrifugeDirectAeOutputEnabled(data.centrifugeDirectAeOutputEnabled);
			ae2StateHolder.setAeItemInputEnabled(data.aeItemInputEnabled);
			ae2StateHolder.setAeInputNbtIgnore(data.aeInputNbtIgnore);
			ae2StateHolder.setAeItemOutputEnabled(data.aeItemOutputEnabled);
			ae2StateHolder.setAeFluidOutputEnabled(data.aeFluidOutputEnabled);
			// 恢复输入过滤器和条目
			Ae2InputFilter filter = ae2StateHolder.getOrCreateInputFilter();
			if (data.aeInputFilterNbt != null) {
				filter.load(data.aeInputFilterNbt.copy());
			} else {
				restoreLegacyFilterData(data, filter);
			}
		}

		if (data.aePendingState != null) {
			ae2StateHolder.loadPendingItems(data.aePendingState.copy());
		}

		if (data.multiFluidTanksNbt != null) {
			if (fluidOutputHolder instanceof MultiFluidTankHolder multiHolder) {
				multiHolder.readFromNBT(data.multiFluidTanksNbt, provider);
			} else {
				try {
					mergeMultiFluidIntoSingleTank(data.multiFluidTanksNbt, provider, fluidOutputHolder);
				} catch (RuntimeException invalid) {
					Tag raw = data.multiFluidTanksNbt.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS);
					if (raw != null) data.unresolvedFluidState = raw.copy();
				}
			}
		}

		restoreItemStackDeepCopies(data, targetInputSlots, targetOutputSlots, targetEnergySlot);
	}

	/**
	 * 旧升级数据的回退恢复路径（{@code aeInputFilterNbt == null}）。
	 * <p>
	 * 只能恢复 legacy 三张平行 map 携带的 mode/precise/entries/amounts/unlimited。
	 * <b>保留库存相关字段（directReserveAmounts / directNetworkStock /
	 * globalNetworkStock / globalReserveAmount / unlimitedAllFallback）在 legacy 格式里
	 * 根本不存在</b>，因此这里无可恢复之物 —— 它们随 {@link Ae2InputFilter#save} 的完整
	 * 快照走 {@code aeInputFilterNbt} 主链路，当前版本产生的升级数据一律带 NBT 快照，
	 * 只有「升级器物品在旧版本里就已装好状态、跨版本再粘贴」才会落到本方法，
	 * 此时新过滤器保持构造默认值（无保留、无全局库存模式）是唯一可能且安全的行为。
	 */
	private static void restoreLegacyFilterData(CentrifugeUpgradeData data, Ae2InputFilter filter) {
		Ae2InputFilter.FilterMode[] modes = Ae2InputFilter.FilterMode.values();
		if (data.aeInputFilterMode >= 0 && data.aeInputFilterMode < modes.length) {
			filter.setFilterMode(modes[data.aeInputFilterMode]);
		}
		filter.setPreciseMode(data.preciseMode);
		filter.clearEntries();
		if (data.aeInputFilterEntries == null) return;
		for (Map.Entry<Integer, String> entry : data.aeInputFilterEntries.entrySet()) {
			int idx = entry.getKey();
			if (idx < 0 || idx >= MAX_FILTER_INDEX) continue;
			filter.setEntryAtIndex(idx, entry.getValue());
			if (data.aeInputFilterAmounts != null) {
				Long amount = data.aeInputFilterAmounts.get(idx);
				if (amount != null) filter.setDirectAmountAt(idx, amount);
			}
			if (data.aeInputFilterUnlimited != null
					&& Boolean.TRUE.equals(data.aeInputFilterUnlimited.get(idx))) {
				filter.toggleDirectUnlimitedAt(idx);
			}
		}
	}

	/** 父类能从仍有效的工厂槽引用恢复物品，基础机被清空的槽则依赖升级快照。 */
	private static void restoreItemStackDeepCopies(
			CentrifugeUpgradeData data,
			@Nullable List<IInventorySlot> targetInputSlots,
			@Nullable List<IInventorySlot> targetOutputSlots,
			@Nullable IInventorySlot targetEnergySlot) {
		if (data.outputItems != null && targetOutputSlots != null) {
			int sourceLanes = data.inputSlots.size();
			int targetLanes = targetInputSlots == null ? sourceLanes : targetInputSlots.size();
			// Mekanism 先按车道排列主、副输出，再由本模组把所有第三槽追加到末尾。
			int firstTertiary = 2 * sourceLanes;
			int shift = 0;
			if (targetLanes > sourceLanes && data.outputItems.size() == 3 * sourceLanes
					&& targetOutputSlots.size() == 3 * targetLanes) {
				shift = 2 * (targetLanes - sourceLanes);
			}
			int count = Math.min(data.outputItems.size(), targetOutputSlots.size());
			for (int i = 0; i < count; i++) {
				int destination = i < firstTertiary ? i : i + shift;
				restoreSnapshot(targetOutputSlots.get(destination), data.outputItems.get(i));
			}
		}
		if (data.inputItems != null && targetInputSlots != null) {
			for (int i = 0; i < data.inputItems.size() && i < targetInputSlots.size(); i++) {
				restoreSnapshot(targetInputSlots.get(i), data.inputItems.get(i));
			}
		}
		if (data.energyItem != null && targetEnergySlot != null) {
			restoreSnapshot(targetEnergySlot, data.energyItem);
		}
	}

	private static void restoreSnapshot(IInventorySlot target, ItemStack saved) {
		if (ItemStack.matches(target.getStack(), saved)) return;
		// 与 Mekanism 的存档恢复一致。旧物品即使失去配方或充能能力，仍归原槽所有。
		((BasicInventorySlotAccessor) target).productivebeesgenesis$setStackUnchecked(saved);
	}

	/** 先完整解析并规划容量，再一次写入。无法恢复时由调用方保留原始 NBT。 */
	private static void mergeMultiFluidIntoSingleTank(@NotNull CompoundTag multiFluidTanksNbt,
			@NotNull HolderLookup.Provider provider, @Nullable IFluidTankHolder fluidOutputHolder) {
		Tag raw = multiFluidTanksNbt.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS);
		if (raw == null) return;
		List<FluidStack> saved = MultiFluidTankNbtCodec.decode(raw, provider);
		List<IExtendedFluidTank> tanks = fluidOutputHolder == null ? List.of() : fluidOutputHolder.getTanks(null);
		FluidStack[] layout = MultiFluidTankNbtCodec.plan(saved, tanks);
		for (int index = 0; index < layout.length; index++) tanks.get(index).setStack(layout[index]);
	}

}
