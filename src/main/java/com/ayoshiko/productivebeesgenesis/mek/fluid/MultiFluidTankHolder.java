package com.ayoshiko.productivebeesgenesis.mek.fluid;

import mekanism.api.AutomationType;
import mekanism.api.IContentsListener;
import mekanism.api.fluid.IExtendedFluidTank;
import com.ayoshiko.productivebeesgenesis.inventory.OutputFluidTank;
import mekanism.common.capabilities.holder.fluid.IFluidTankHolder;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.IntPredicate;

/**
	 * 多流体槽管理器 — 构造时预分配全部 maxTanks 个空槽
	 * <br/>
	 * <b>设计背景：</b>离心机高并行工厂处理多种蜜脾时,不同蜜脾产出不同流体类型。
	 * 原按需分配导致客户端(1 槽)与服务端(2+槽)槽位数量不一致,引发 MEK DataSlot 索引偏移。
	 * 预分配全部 maxTanks 个空槽确保两端槽位数量始终一致(= maxTanks = tier.processes),
	 * 消除 MEK addContainerTrackers 注册的 SyncableFluidStack 数量差异。
	 * <p>
	 * <b>设计原则：</b>
	 * <ul>
	 *   <li>SRP:仅负责多槽路由与生命周期管理,不涉及配方处理、侧面配置、弹出逻辑</li>
	 *   <li>OCP:槽位分配策略调整仅需扩展本类内部实现</li>
	 *   <li>路由索引归机器逻辑线程所有，外部能力只读固定槽位视图，不读写索引</li>
	 * </ul>
	 * <p>
	 * <b>Task 5 MEK 原生侧面配置集成：</b>实现 {@link IFluidTankHolder},
	 * 通过 {@link #getTanks(Direction)} 的 {@code side == null} 路径暴露所有槽位给 MEK 原生 Ejector。
	 * 本类仅负责槽位数据暴露与按流体类型的路由。
	 *
	 * @since 1.0.0
	 */
public class MultiFluidTankHolder implements IFluidTankHolder {

	/** 普通流体直接用注册对象查表。带组件时必须比较完整补丁，不能仅比较哈希。 */
	private record ComponentFluidKey(Fluid fluid, DataComponentPatch components) {}

	private static Object fluidKey(FluidStack stack) {
		if (stack.isComponentsPatchEmpty()) return stack.getFluid();
		return new ComponentFluidKey(stack.getFluid(), stack.getComponentsPatch());
	}

	/** 每个键可以映射多个槽。预留、写入、回收与加载重建都由宿主串行处理。 */
	private final Map<Object, List<IExtendedFluidTank>> tanksByFluidKey = new HashMap<>();
	private final Set<IExtendedFluidTank> mappedTanks = new HashSet<>();
	private final List<IExtendedFluidTank> tanksInOrder;

	/** 不可变视图 — 避免每次 getTanks() 创建新 ArrayList */
	private final List<IExtendedFluidTank> unmodifiableTanksView;

	/** 外部能力访问的非空槽快照与轮转视图。 */
	private final ExternalFluidTankView externalTankView;

	/** 游戏刻提供器 — 驱动轮转视图；无世界时返回 0 */
	private final LongSupplier gameTimeSupplier;
	private long lastEmptyMappingCheck = Long.MIN_VALUE;

	/** 最大槽位数(构造时传入,等于预分配数量) */
	private final int maxTanks;

	/** 槽位内容变更监听器(由外部 TileEntity 传入) */
	private final IContentsListener listener;

	/**
	 * 每种流体类型最大占用槽位数
	 * <br/>
	 * v2.0.9: 防止高产出流体（如蜂蜜）占用所有槽位，为其他流体预留空位
	 * 配置值 0 表示自动计算为 Math.max(1, maxTanks / 2)
	 */
	private final int maxTanksPerFluid;
	private Tag unresolvedSavedData;

	/**
	 * 构造多流体槽管理器,预分配全部 maxTanks 个空槽
	 * <br/>
	 * 预分配确保客户端/服务端槽位数量始终一致(= maxTanks),
	 * 消除 MEK addContainerTrackers 注册的 SyncableFluidStack 数量差异导致的 DataSlot 索引偏移。
	 * <p>
	 * v2.0.9: 新增 maxTanksPerFluidConfig 参数，支持每种流体类型槽位配额
	 *
	 * @param maxTanks              最大槽位数(预分配数量,= tier.processes)
	 * @param tankCapacity          单槽容量(mB)
	 * @param listener              槽位内容变更监听器
	 * @param maxTanksPerFluidConfig 每种流体最大槽位数配置（0=自动计算 maxTanks/2）
	 * @param gameTimeSupplier      游戏刻提供器（驱动外部轮转视图；null 视为恒 0）
	 */
	public MultiFluidTankHolder(int maxTanks, int tankCapacity, IContentsListener listener,
			int maxTanksPerFluidConfig, @Nullable LongSupplier gameTimeSupplier) {
		this(maxTanks, tankCapacity, listener, maxTanksPerFluidConfig, gameTimeSupplier, () -> true);
	}

	public MultiFluidTankHolder(int maxTanks, int tankCapacity, IContentsListener listener,
			int maxTanksPerFluidConfig, @Nullable LongSupplier gameTimeSupplier,
			BooleanSupplier externalExtractionAllowed) {
        this(maxTanks, tankCapacity, listener, maxTanksPerFluidConfig, gameTimeSupplier,
                index -> externalExtractionAllowed.getAsBoolean());
    }

    public MultiFluidTankHolder(int maxTanks, int tankCapacity, IContentsListener listener,
            int maxTanksPerFluidConfig, @Nullable LongSupplier gameTimeSupplier,
            IntPredicate extractionAllowed) {
		if (maxTanks < 1) {
			throw new IllegalArgumentException("maxTanks 必须 >= 1，实际: " + maxTanks);
		}
		if (tankCapacity < 0) {
			throw new IllegalArgumentException("tankCapacity 必须 >= 0，实际: " + tankCapacity);
		}
		this.maxTanks = maxTanks;
		this.listener = listener;
		this.tanksInOrder = new ArrayList<>(maxTanks);
		// v2.0.9: 解析 maxTanksPerFluid 配置，0 表示自动计算为 maxTanks/2
		this.maxTanksPerFluid = (maxTanksPerFluidConfig <= 0)
				? Math.max(1, maxTanks / 2)
				: maxTanksPerFluidConfig;
		this.externalTankView = new ExternalFluidTankView(tanksInOrder);
		// 预分配 maxTanks 个空槽；监听器同时失效外部快照并转发原始 listener。
		// output 模式:可提取不可外部插入,符合离心机输出槽语义
		for (int i = 0; i < maxTanks; i++) {
            int tankIndex = i;
			tanksInOrder.add(new OutputFluidTank(tankCapacity,
					(stack, automation) -> unresolvedSavedData == null
							&& extractionAllowed.test(tankIndex),
					(stack, automation) -> unresolvedSavedData == null && automation == AutomationType.INTERNAL,
					stack -> true, this::onTankContentsChanged));
		}
		this.unmodifiableTanksView = Collections.unmodifiableList(tanksInOrder);
		this.gameTimeSupplier = gameTimeSupplier == null ? () -> 0L : gameTimeSupplier;
	}

	/** 槽内容变更时使外部活跃槽快照失效，并转发原有 Mekanism 监听器。 */
	private void onTankContentsChanged() {
		externalTankView.invalidate();
		if (listener != null) {
			listener.onContentsChanged();
		}
	}

	/** 先填同类型的已分配槽，再按单流体配额分配新槽。 */
	@Nullable
	public IExtendedFluidTank getTankForInsert(FluidStack stack) {
		if (unresolvedSavedData != null || stack.isEmpty()) return null;
		Object key = fluidKey(stack);
		List<IExtendedFluidTank> existing = tanksByFluidKey.get(key);
		if (existing != null) {
			IExtendedFluidTank available = firstAvailable(existing);
			if (available != null || existing.size() >= maxTanksPerFluid) return available;
		}
		return allocateTank(key);
	}

	@Nullable
	private static IExtendedFluidTank firstAvailable(List<IExtendedFluidTank> tanks) {
		for (int i = 0; i < tanks.size(); i++) {
			IExtendedFluidTank tank = tanks.get(i);
			if (tank.getFluidAmount() < tank.getCapacity()) return tank;
		}
		return null;
	}

	/** 预留时每种流体只占一个槽，避免抢占其他车道的空槽。 */
	public void reserveTankForType(FluidStack stack) {
		if (unresolvedSavedData != null || stack.isEmpty()) return;
		Object key = fluidKey(stack);
		if (!tanksByFluidKey.containsKey(key)) allocateTank(key);
	}

	@Nullable
	private IExtendedFluidTank allocateTank(Object key) {
		if (getEmptyTankCount() == 0) return null;
		for (IExtendedFluidTank tank : tanksInOrder) {
			if (tank.isEmpty() && mappedTanks.add(tank)) {
				tanksByFluidKey.computeIfAbsent(key, unused -> new ArrayList<>(1)).add(tank);
				return tank;
			}
		}
		return null;
	}

	/**
	 * 返回所有预分配槽列表
	 * <br/>
	 * 供 Ejector / Ae2FluidPusher 遍历弹出。返回不可变视图,调用方修改会抛出
	 * {@link UnsupportedOperationException};由于 tanksInOrder 构造后结构固定,
	 * 视图内容与内部状态实时同步。第 0 个槽为主槽,配合
	 * 主槽优先的弹出顺序。
	 *
	 * @return 槽位列表的不可变视图(按预分配顺序,第 0 个为主槽)
	 */
	@NotNull
	public List<IExtendedFluidTank> getTanks() {
		return unmodifiableTanksView;
	}

	/**
	 * IFluidTankHolder 接口实现 — 按侧面返回槽列表
	 * <br/>
	 * <b>side == null（内部访问）</b>：返回原始顺序的不可变视图。GUI 的 SyncableFluidStack、
	 * NBT 序列化、MEK Ejector 都走这条路径，槽位索引必须稳定，绝不能轮转。
	 * <p>
	 * <b>side != null（外部能力访问）</b>：返回当前非空槽的按游戏刻轮转视图。
	 * Mekanism 把本方法的结果直接暴露成 {@code IFluidHandler}
	 * （{@code FluidHandlerManager} → {@code ProxyFluidHandler}），而大量物流模组的抽取实现是
	 * 「{@code drain(int)}」或「从 tank 0 开始扫到配额用尽」，前者在 Mekanism 内部会锁定
	 * <em>第一个非空罐</em>的流体类型。结果是主槽被反复清空、其余槽永远排不上队，
	 * 高等级工厂（processes 个流体槽）很快因流体槽满而停机。
	 * 轮转视图让每个槽都能周期性地成为「第 0 个」，且同刻内索引语义保持稳定
	 * （见 {@link ExternalFluidTankView}）。该行为固定启用，无需配置。
	 * <p>
	 * 侧面过滤仍不在此处做：所有侧面都暴露当前非空槽位（空仓保留一个哨兵槽）。这是有意为之——
	 * 物流网络类模组在能力返回 null 时会把该节点/网络长期挂起，
	 * 「按侧面隐藏流体能力」会让贴错面的节点永久失效，得不偿失。
	 * 输出方向控制由 MEK Ejector 的侧面配置负责（弹出走 side == null 路径）。
	 *
	 * @param side 侧面方向(null 表示内部访问)
	 * @return 槽位列表
	 */
	@NotNull
	@Override
	public List<IExtendedFluidTank> getTanks(@Nullable Direction side) {
		if (side == null) return unmodifiableTanksView;
		return externalTankView.forTick(gameTimeSupplier.getAsLong());
	}

	@NotNull
	public IExtendedFluidTank getPrimaryTank() {
		return tanksInOrder.getFirst();
	}

	@NotNull
	public IExtendedFluidTank getOrCreatePrimaryTank() {
		return getPrimaryTank();
	}

	/** 同类罐无空间且达到配额或没有未映射空槽时，限制当前车道的跨批加工。 */
	public boolean isTypeMismatch(FluidStack stack) {
		if (stack.isEmpty()) return false;
		List<IExtendedFluidTank> tanks = tanksByFluidKey.get(fluidKey(stack));
		if (tanks == null) return getEmptyTankCount() == 0;
		if (firstAvailable(tanks) != null) return false;
		return tanks.size() >= maxTanksPerFluid || getEmptyTankCount() == 0;
	}

	/**
	 * 返回当前预分配槽位数
	 *
	 * @return 槽位数(= maxTanks)
	 */
	public int getTankCount() {
		return tanksInOrder.size();
	}

	/**
	 * 返回最大槽位数
	 *
	 * @return 最大槽位数
	 */
	public int getMaxTanks() {
		return maxTanks;
	}

	/**
	 * 返回未映射空槽数量
	 * <br/>
	 * v2.0.9: 供 MultiFluidTankHostHelper.canAllocateNewFluidTank 使用
	 * 修复 BUG #1：原实现检查 getTankCount() < getMaxTanks()，预分配后永远为 false
	 *
	 * @return 未映射空槽数量
	 */
	public int getEmptyTankCount() {
		return maxTanks - mappedTanks.size();
	}

	/** 各等级工厂在预留本轮配方前调用。跳过的加速子刻不进入此处。 */
	public void beginServerProcessingPass() {
		long now = gameTimeSupplier.getAsLong();
		if (lastEmptyMappingCheck != Long.MIN_VALUE && now >= lastEmptyMappingCheck
				&& now - lastEmptyMappingCheck < 100) {
			return;
		}
		lastEmptyMappingCheck = now;
		if (getEmptyTankCount() == 0) {
			reclaimEmptyTanks();
		}
	}

	/** 仅释放已抽空的类型映射，保留原生槽顺序及客户端同步索引。 */
	public void reclaimEmptyTanks() {
		var it = tanksByFluidKey.values().iterator();
		while (it.hasNext()) {
			List<IExtendedFluidTank> tanks = it.next();
			for (int i = tanks.size() - 1; i >= 0; i--) {
				if (tanks.get(i).isEmpty()) {
					IExtendedFluidTank released = tanks.remove(i);
					mappedTanks.remove(released);
				}
			}
			if (tanks.isEmpty()) it.remove();
		}
	}

	// ===== NBT 序列化(扳手拆卸持久化)— 委托给 MultiFluidTankNbtCodec =====

	/**
	 * 将所有非空槽位的 FluidStack 序列化到 NBT
	 * <br/>
	 * 委托给 {@link MultiFluidTankNbtCodec#writeToNBT},保持封装性。
	 * 空槽跳过不保存,减少 NBT 大小。
	 *
	 * @param nbt      目标 NBT(写入到 {@code NBT_KEY_MULTI_FLUID_TANKS} 键下)
	 * @param provider 注册表访问器(FluidStack.save 需要)
	 */
	public synchronized void writeToNBT(CompoundTag nbt, HolderLookup.Provider provider) {
		MultiFluidTankNbtCodec.writeToNBT(this, nbt, provider);
	}

	/**
	 * 从 NBT 反序列化并恢复槽位内容
	 * <br/>
	 * 委托给 {@link MultiFluidTankNbtCodec#readFromNBT}。
	 * 先校验完整布局，再恢复库存和分槽索引。无法解析的原始数据由持有者保管。
	 *
	 * @param nbt      源 NBT(从 {@code NBT_KEY_MULTI_FLUID_TANKS} 键读取)
	 * @param provider 注册表访问器(FluidStack.parseOptional 需要)
	 */
	public synchronized void readFromNBT(CompoundTag nbt, HolderLookup.Provider provider) {
		MultiFluidTankNbtCodec.readFromNBT(this, nbt, provider);
	}

	// ===== Package-private getters 供 MultiFluidTankNbtCodec 访问内部字段 =====

	/** 供 NbtCodec 访问预分配槽位列表(用于遍历序列化/清空内容) */
	List<IExtendedFluidTank> getTanksInOrderForCodec() {
		return tanksInOrder;
	}

	Tag getUnresolvedSavedData() {
		return unresolvedSavedData;
	}

	public boolean hasUnresolvedSavedData() {
		return unresolvedSavedData != null;
	}

	void preserveUnresolvedSavedData(CompoundTag snapshot) {
		unresolvedSavedData = snapshot;
	}

	void acceptNativeInventory() {
		unresolvedSavedData = null;
		rebuildMappings();
	}

	void restoreLayout(FluidStack[] layout) {
		if (layout.length != tanksInOrder.size()) throw new IllegalArgumentException("Invalid fluid layout");
		unresolvedSavedData = null;
		for (int index = 0; index < layout.length; index++) tanksInOrder.get(index).setStack(layout[index]);
		rebuildMappings();
	}

	/** 父类已恢复规范罐库存时只重建映射，不能再把自定义副本累加一次。 */
	public void rebuildMappings() {
		tanksByFluidKey.clear();
		mappedTanks.clear();
		for (IExtendedFluidTank tank : tanksInOrder) {
			FluidStack stack = tank.getFluid();
			if (stack.isEmpty()) continue;
			tanksByFluidKey.computeIfAbsent(fluidKey(stack), key -> new ArrayList<>(1)).add(tank);
			mappedTanks.add(tank);
		}
		externalTankView.invalidate();
	}

}
