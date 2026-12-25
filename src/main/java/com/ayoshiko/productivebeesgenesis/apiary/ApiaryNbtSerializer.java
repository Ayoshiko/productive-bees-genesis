package com.ayoshiko.productivebeesgenesis.apiary;

import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2IntegrationLoader;
import com.ayoshiko.productivebeesgenesis.util.DevLog;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import mekanism.common.inventory.slot.BasicInventorySlot;
import mekanism.common.tile.component.ITileComponent;
import mekanism.common.upgrade.IUpgradeData;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
	 * 蜂箱 NBT 序列化器
	 * <br/>
	 * 从 {@link TileEntityMekApiary} 拆分，单一职责管理蜂箱数据的持久化与升级数据流转：
	 * <ul>
	 *   <li>{@link #saveApiaryState} / {@link #loadApiaryState} — 存档读写（蜜蜂槽/喂食槽/PB升级/选中槽）</li>
	 *   <li>{@link #saveCustomData} — 扳手拆卸持久化（BLOCK_ENTITY_DATA 组件）</li>
	 *   <li>{@link #buildUpgradeData} — ItemTierInstaller 升级时保存完整状态</li>
	 *   <li>{@link #applyUpgradeData} — 升级后恢复状态到新方块</li>
	 * </ul>
	 * <p>
	 * 通过组合关系持有 {@link TileEntityMekApiary} 引用。super.saveAdditional/loadAdditional
	 * 由调用方（@Override 方法）负责，本类仅处理蜂箱特有数据。
	 * <p>
	 * 线程安全：序列化在服务端主线程执行。
	 */
class ApiaryNbtSerializer {

	/** NBT key — 选中蜜蜂槽位 */
	static final String NBT_KEY_SELECTED_BEE = "productivebeesgenesis_selected_bee";
	static final String NBT_KEY_DIRECT_EJECT = "productivebeesgenesis_direct_eject";
	static final String NBT_KEY_DIRECT_AE_OUTPUT = "productivebeesgenesis_direct_ae_output";
	static final String NBT_KEY_CENTRIFUGE_PRIORITY = "productivebeesgenesis_centrifuge_priority";
	/** NBT key — 产物直通（相邻容器）开关（默认开启，旧存档无此键时保持开启） */
	static final String NBT_KEY_DIRECT_CONTAINER_OUTPUT = "productivebeesgenesis_direct_container_output";
	/** NBT key — 喂食槽转化开关（默认关闭，旧存档无此键时保持关闭） */
	static final String NBT_KEY_FEEDER_CONVERSION = "productivebeesgenesis_feeder_conversion";

	/**
	 * NBT key — 蜂箱内部流体罐内容
	 * <br/>
	 * 修复 v14：存档保存和扳手拆卸时持久化蜂箱流体罐内容。
	 * 结构与 {@link #buildUpgradeData} 中的 fluidNbt 对齐，均使用 "Fluid" 子标签，
	 * 保持 DRY（同一序列化格式在存档/拆卸/升级三个路径复用）。
	 */
	static final String NBT_KEY_APIARY_FLUID = "productivebeesgenesis_apiary_fluid";
	private static final String NBT_KEY_PENDING_FLUID_AMOUNT = "PendingAmount";
	private static final String NBT_KEY_PENDING_FLUID = "PendingFluid";

	// ===== 模块 3：镐子破坏持久化 — 补充 saveCustomData 缺失的槽位 =====
	// 原 saveCustomData 通过 writeApiaryStateTo 已保存蜜蜂槽/喂食槽/PB升级/流体罐/outputBuffer/选中槽位，
	// 但未保存产物输出槽/蜂笼输入槽/蜂笼输出槽/能量槽，导致镐子破坏时这些槽位物品丢失或爆出到世界。
	// 以下 key 仅在 saveCustomData（扳手/镐子拆卸）路径写入，不写入存档（存档由 MEK ITEM_CONTAINER 保存）。

	/** NBT key — 产物输出槽列表（ListTag，每个元素为 BasicInventorySlot.serializeNBT） */
	private static final String NBT_KEY_DROP_OUTPUT_SLOTS = "productivebeesgenesis_drop_output_slots";

	/** NBT key — 蜂笼输入槽（BasicInventorySlot.serializeNBT） */
	private static final String NBT_KEY_DROP_CAGE_IN_SLOT = "productivebeesgenesis_drop_cage_in_slot";

	/** NBT key — 蜂笼输出槽（BasicInventorySlot.serializeNBT） */
	private static final String NBT_KEY_DROP_CAGE_OUT_SLOT = "productivebeesgenesis_drop_cage_out_slot";
	private static final String NBT_KEY_DROP_GENE_TREAT_SLOT = "productivebeesgenesis_drop_gene_treat_slot";

	/** NBT key — 能量槽（EnergyInventorySlot.serializeNBT） */
	private static final String NBT_KEY_DROP_ENERGY_SLOT = "productivebeesgenesis_drop_energy_slot";

	/** NBT key — schema 版本字段名，用于版本化数据完整性校验 */
	private static final String NBT_KEY_SCHEMA_VERSION = "productivebeesgenesis_nbt_schema_version";

	/** 当前 NBT schema 版本（向后兼容：旧存档无此字段时按 version=1 处理） */
	private static final int NBT_SCHEMA_VERSION = 1;

	/** 所属方块实体 */
	private final TileEntityMekApiary tile;
	private final ApiaryUpgradeRecovery upgradeRecovery;
	private Tag invalidFluidData;

	/**
	 * 构造蜂箱 NBT 序列化器
	 *
	 * @param tile 所属方块实体
	 */
	ApiaryNbtSerializer(TileEntityMekApiary tile) {
		this.tile = tile;
		this.upgradeRecovery = new ApiaryUpgradeRecovery(tile);
	}

	ApiaryUpgradeRecovery upgradeRecovery() {
		return upgradeRecovery;
	}

	// ===== 存档读写 =====

	/**
	 * 保存蜂箱特有状态到 NBT（不含 super 和 AE2 节点）
	 * <br/>
	 * 由 {@link TileEntityMekApiary#saveAdditional} 在调用 super 后调用。
	 */
	void saveApiaryState(@NotNull CompoundTag nbt, @NotNull HolderLookup.Provider provider) {
		writeApiaryStateTo(nbt, provider);
	}

	/**
	 * 将蜂箱特有状态写入 NBT — saveApiaryState 和 saveCustomData 的共用逻辑（DRY）
	 * <br/>
	 * 修复 v14：追加流体罐序列化，确保存档保存和扳手拆卸时蜂箱内部流体不丢失。
	 * 流体 NBT 结构（{@code { "Fluid": FluidStack }）与 {@link #buildUpgradeData} 对齐，
	 * 保持三路径（存档/拆卸/升级）序列化格式一致。
	 *
	 * @param nbt      目标 NBT 标签
	 * @param provider 注册表访问器
	 */
	private void writeApiaryStateTo(@NotNull CompoundTag nbt, @NotNull HolderLookup.Provider provider) {
		upgradeRecovery.save(nbt);
		nbt.putInt(NBT_KEY_SCHEMA_VERSION, NBT_SCHEMA_VERSION);
		tile.getSlotManager().saveBeeSlots(nbt);
		tile.feederSlotManager.saveFeederSlots(nbt, provider);
		tile.pbUpgradeHandler.savePbUpgradeCounts(nbt);
		tile.pbUpgradeHandler.saveSlots(nbt, provider);
		nbt.putInt(NBT_KEY_SELECTED_BEE, tile.getSelectedBeeSlot());
		nbt.putBoolean(NBT_KEY_DIRECT_EJECT, tile.isDirectEjectEnabled());
		nbt.putBoolean(NBT_KEY_DIRECT_AE_OUTPUT, tile.isDirectAeOutputEnabled());
		nbt.putBoolean(NBT_KEY_CENTRIFUGE_PRIORITY, tile.isCentrifugePriorityEnabled());
		nbt.putBoolean(NBT_KEY_DIRECT_CONTAINER_OUTPUT, tile.isDirectContainerOutputEnabled());
		nbt.putBoolean(NBT_KEY_FEEDER_CONVERSION, tile.isFeederConversionEnabled());
		nbt.put(GeneTreatRestockState.NBT_KEY, tile.getGeneTreatRestock().save(provider));
		// 修复 v14：序列化流体罐内容（非空时写入，避免空标签）
		FluidStack fluid = tile.getFluidTank().getFluid();
		FluidStack pendingTemplate = tile.getPendingHoneyFluidTemplate();
		long pendingAmount = tile.getPendingHoneyFluidAmount();
		if (invalidFluidData != null) {
			nbt.put(NBT_KEY_APIARY_FLUID, invalidFluidData.copy());
		} else if (!fluid.isEmpty() || pendingAmount > 0 && pendingTemplate != null && !pendingTemplate.isEmpty()) {
			CompoundTag fluidNbt = new CompoundTag();
			if (!fluid.isEmpty()) fluidNbt.put("Fluid", fluid.save(provider));
			if (pendingAmount > 0 && pendingTemplate != null && !pendingTemplate.isEmpty()) {
				fluidNbt.putLong(NBT_KEY_PENDING_FLUID_AMOUNT, pendingAmount);
				fluidNbt.put(NBT_KEY_PENDING_FLUID, pendingTemplate.save(provider));
			}
			nbt.put(NBT_KEY_APIARY_FLUID, fluidNbt);
		}
		// F4: 序列化产物溢出缓冲区（非空时写入，向后兼容旧存档）
		CompoundTag bufferTag = tile.getOutputBuffer().save(provider);
		if (!bufferTag.isEmpty()) {
			nbt.put(ApiaryOutputBuffer.nbtKey(), bufferTag);
		}
	}

	/**
	 * 从 NBT 加载蜂箱特有状态（不含 super 和 AE2 节点）
	 * <br/>
	 * 由 {@link TileEntityMekApiary#loadAdditional} 在调用 super 后调用。
	 * 修复 v14：追加流体罐反序列化，恢复存档/扳手拆卸时保存的流体内容。
	 * 此处还原同一份库存快照；super 可能已恢复同一个罐，不能再次追加。
	 * PB 升级槽位与数量均从 NBT 恢复；持久化数量不受当前安装上限裁剪。
	 */
	void loadApiaryState(@NotNull CompoundTag nbt, @NotNull HolderLookup.Provider provider) {
		upgradeRecovery.load(nbt);
		tile.getGeneTreatRestock().loadRoot(nbt, provider);
		int schemaVersion = nbt.getInt(NBT_KEY_SCHEMA_VERSION);
		if (schemaVersion < 1) {
			schemaVersion = 1; // 向后兼容：旧存档无此字段时按 version=1 处理
		}
		tile.getSlotManager().loadBeeSlots(nbt);
		tile.feederSlotManager.loadFeederSlots(nbt, provider);
		tile.pbUpgradeHandler.loadSlots(nbt, provider);
		tile.pbUpgradeHandler.loadPbUpgradeCounts(nbt, provider);
		// 边界检查：读取的选中槽位超出当前蜂箱容量时重置为未选择（参考 applyUpgradeData 第 226-231 行）
		int selectedBeeSlot = nbt.getInt(NBT_KEY_SELECTED_BEE);
		int maxBeeSlot = tile.getBeeSlotCount();
		if (selectedBeeSlot < -1 || selectedBeeSlot >= maxBeeSlot) {
			selectedBeeSlot = -1;
		}
		tile.setSelectedBeeSlot(selectedBeeSlot);
		// 旧存档没有该键，保留默认开启行为。
		if (nbt.contains(NBT_KEY_DIRECT_EJECT, Tag.TAG_BYTE)) {
			tile.setDirectEjectEnabled(nbt.getBoolean(NBT_KEY_DIRECT_EJECT));
		}
		if (nbt.contains(NBT_KEY_DIRECT_AE_OUTPUT, Tag.TAG_BYTE)) {
			tile.setDirectAeOutputEnabled(nbt.getBoolean(NBT_KEY_DIRECT_AE_OUTPUT));
		}
		if (nbt.contains(NBT_KEY_CENTRIFUGE_PRIORITY, Tag.TAG_BYTE)) {
			tile.setCentrifugePriorityEnabled(nbt.getBoolean(NBT_KEY_CENTRIFUGE_PRIORITY));
		}
		// 旧存档没有该键，保留默认开启（直通此前只由全局配置控制）。
		if (nbt.contains(NBT_KEY_DIRECT_CONTAINER_OUTPUT, Tag.TAG_BYTE)) {
			tile.setDirectContainerOutputEnabled(nbt.getBoolean(NBT_KEY_DIRECT_CONTAINER_OUTPUT));
		}
		// 旧存档没有该键，保留默认关闭行为（转化需玩家显式开启）。
		if (nbt.contains(NBT_KEY_FEEDER_CONVERSION, Tag.TAG_BYTE)) {
			tile.setFeederConversionEnabled(nbt.getBoolean(NBT_KEY_FEEDER_CONVERSION));
		}
		loadFluidData(nbt.get(NBT_KEY_APIARY_FLUID), provider);
		// 完整快照没有积压产物时也要重置恢复进度，避免新读入的蜂蜜沿用上次失败的状态。
		tile.getOutputBuffer().loadRaw(provider, nbt.get(ApiaryOutputBuffer.nbtKey()));
		// 模块 3 Bug 1：反序列化镐子破坏/扳手拆卸冗余保存的槽位（向后兼容：旧存档无此键时跳过）
		// 这些键仅由 saveCustomData 写入，存档加载时通常不存在，由 MEK ITEM_CONTAINER 接管恢复
		loadDropSlotsFromNbt(nbt, provider);
	}

	private void loadFluidData(Tag raw, HolderLookup.Provider provider) {
		invalidFluidData = null;
		tile.setPendingHoneyFluid(0L, null);
		if (raw == null) return;
		try {
			if (!restoreFluidData(raw, provider, false)) {
				// 只有兼容快照的旧存档需保留原文，等首次服务器更新再恢复。
				invalidFluidData = raw.copy();
			}
		} catch (RuntimeException | LinkageError failure) {
			invalidFluidData = raw.copy();
			DevLog.warn("nbt_serialize", "蜂箱 {} 流体原始数据已保管，停止覆盖: {}", tile.getBlockPos(), failure.getMessage());
		}
	}

	private boolean restoreFluidData(Tag raw, HolderLookup.Provider provider, boolean afterLoad) {
		var tank = tile.getFluidTank();
		FluidStack stored = tank.getFluid();
		long pending = 0;
		FluidStack template = FluidStack.EMPTY;
		if (raw == null) {
			// 旧物品可能只有 Mekanism 附件，待排余额已经在加载自定义数据时恢复。
			pending = tile.getPendingHoneyFluidAmount();
			if (pending > 0) template = tile.getPendingHoneyFluidTemplate();
		} else {
			if (!(raw instanceof CompoundTag data)
					|| !Set.of("Fluid", NBT_KEY_PENDING_FLUID_AMOUNT, NBT_KEY_PENDING_FLUID).containsAll(data.getAllKeys())) {
				throw new IllegalArgumentException("Invalid apiary fluid data");
			}
			if (data.contains("Fluid")) {
				stored = readHoney(provider, data, "Fluid");
				if (!tank.isEmpty() && !FluidStack.matches(tank.getFluid(), stored)) {
					throw new IllegalStateException("Conflicting apiary tank snapshots");
				}
			}
			if (data.contains(NBT_KEY_PENDING_FLUID_AMOUNT) || data.contains(NBT_KEY_PENDING_FLUID)) {
				if (!data.contains(NBT_KEY_PENDING_FLUID_AMOUNT, Tag.TAG_LONG)
						|| data.getLong(NBT_KEY_PENDING_FLUID_AMOUNT) <= 0) {
					throw new IllegalArgumentException("Invalid pending fluid");
				}
				pending = data.getLong(NBT_KEY_PENDING_FLUID_AMOUNT);
				template = readHoney(provider, data, NBT_KEY_PENDING_FLUID);
			}
		}
		int excess = stored.getAmount() - tank.getCapacity();
		if (excess > 0) {
			if (!tank.isFluidValid(stored) || pending > 0 && !FluidStack.isSameFluidSameComponents(stored, template)) {
				throw new IllegalArgumentException("Conflicting pending honey components");
			}
			long combined = Math.addExact(pending, excess);
			if (!afterLoad) {
				if (tank.isEmpty()) return false;
				// 原生库存已与快照核对。物品可能在放置前取过液，第一次服务器更新只拆分最终的罐内余量。
				tile.setPendingHoneyFluid(pending, template);
				return true;
			}
			pending = combined;
			verifyTankReceipt(stored, provider);
			template = stored;
			stored = stored.copyWithAmount(tank.getCapacity());
		}
		// 本字段是已有库存的兼容快照；全部成功后才恢复，不追加第二份。
		if (!FluidStack.matches(tank.getFluid(), stored)) tank.setStack(stored);
		tile.setPendingHoneyFluid(pending, template);
		return true;
	}

	private void verifyTankReceipt(FluidStack stored, HolderLookup.Provider provider) {
		OutputCustody custody = OutputCustody.of(tile);
		if (custody.localOutputBlocked() || custody.localFluidBlocked(0)) {
			custody.retryDecode(provider);
		}
		if (!custody.localOutputBlocked() && custody.localFluidBlocked(0)) {
			// 核对拆分前的完整数量。已知余量留在原记录，恢复生产后再由弹出组件回填。
			custody.localFluid(0).verifyLocalFluidReceipt(() -> stored);
		}
		if (custody.localOutputBlocked() || custody.localFluidBlocked(0)) {
			throw new IllegalStateException("Apiary fluid handoff is unresolved");
		}
	}

	private FluidStack readHoney(HolderLookup.Provider provider, CompoundTag data, String key) {
		if (!(data.get(key) instanceof CompoundTag encoded) || !encoded.contains("amount", Tag.TAG_INT)
				|| !Set.of("id", "amount", "components").containsAll(encoded.getAllKeys())) {
			throw new IllegalArgumentException("Invalid apiary fluid stack: " + key);
		}
		FluidStack stack = FluidStack.parse(provider, encoded).orElseThrow();
		if (stack.isEmpty() || !tile.getFluidTank().isFluidValid(stack)) {
			throw new IllegalArgumentException("Invalid apiary honey: " + key);
		}
		return stack;
	}

	boolean hasInvalidFluidData() {
		// 原生罐可能在自定义数据之后由物品附件写入，第一次对外提取前也必须识别超量。
		var tank = tile.getFluidTank();
		return invalidFluidData != null || tank.getFluidAmount() > tank.getCapacity();
	}

	boolean retryInvalidFluidData(HolderLookup.Provider provider) {
		if (!hasInvalidFluidData()) return false;
		try {
			restoreFluidData(invalidFluidData, provider, true);
		} catch (RuntimeException | LinkageError failure) {
			DevLog.warn("nbt_serialize", "蜂箱 {} 流体恢复未完成，保留原始数据: {}", tile.getBlockPos(), failure.getMessage());
			return false;
		}
		invalidFluidData = null;
		tile.setChanged();
		DevLog.info("nbt_serialize", "蜂箱 {} 已自动恢复流体库存和待排余额", tile.getBlockPos());
		return true;
	}

	/**
	 * 反序列化镐子破坏/扳手拆卸冗余保存的槽位 — 供 {@link #loadApiaryState} 调用
	 * <br/>
	 * 模块 3 Bug 1：与 {@link #writeDropSlotsToNbt} 配对，从自定义 NBT 键恢复产物输出槽/
	 * 蜂笼输入槽/蜂笼输出槽/能量槽内容。向后兼容旧存档：缺失任一键时跳过对应槽位恢复，
	 * 不抛 NPE 或 NoSuchFieldError。
	 * <p>
	 * 调用时机：放置机器方块时通过 BLOCK_ENTITY_DATA 组件自动调用 loadAdditional，
	 * 此时 nbt 中包含 saveCustomData 写入的全部键。
	 *
	 * @param nbt      源 NBT 标签
	 * @param provider 注册表访问器
	 */
	private void loadDropSlotsFromNbt(@NotNull CompoundTag nbt, @NotNull HolderLookup.Provider provider) {
		// 产物输出槽列表
		if (nbt.contains(NBT_KEY_DROP_OUTPUT_SLOTS, Tag.TAG_LIST)) {
			ListTag outputList = nbt.getList(NBT_KEY_DROP_OUTPUT_SLOTS, Tag.TAG_COMPOUND);
			List<BasicInventorySlot> currentOutputs = tile.getOutputSlots();
			for (int i = 0; i < outputList.size() && i < currentOutputs.size(); i++) {
				currentOutputs.get(i).deserializeNBT(provider, outputList.getCompound(i));
			}
		}
		// 蜂笼输入槽
		if (nbt.contains(NBT_KEY_DROP_CAGE_IN_SLOT, Tag.TAG_COMPOUND)) {
			tile.getCageInSlot().deserializeNBT(provider, nbt.getCompound(NBT_KEY_DROP_CAGE_IN_SLOT));
		}
		// 蜂笼输出槽
		if (nbt.contains(NBT_KEY_DROP_CAGE_OUT_SLOT, Tag.TAG_COMPOUND)) {
			tile.getCageOutSlot().deserializeNBT(provider, nbt.getCompound(NBT_KEY_DROP_CAGE_OUT_SLOT));
		}
		if (nbt.contains(NBT_KEY_DROP_GENE_TREAT_SLOT, Tag.TAG_COMPOUND)) {
			tile.getGeneTreatSlot().deserializeNBT(provider, nbt.getCompound(NBT_KEY_DROP_GENE_TREAT_SLOT));
		}
		// 能量槽
		if (nbt.contains(NBT_KEY_DROP_ENERGY_SLOT, Tag.TAG_COMPOUND)) {
			tile.getEnergySlot().deserializeNBT(provider, nbt.getCompound(NBT_KEY_DROP_ENERGY_SLOT));
		}
	}

	// ===== 扳手拆卸持久化 =====

	/**
	 * 保存自定义数据为 NBT — 供扳手拆卸/镐子破坏持久化使用（Bug 6 + 模块 3 Bug 1）
	 * <br/>
	 * 仅保存蜂箱特有数据，标准 MEK 数据由 collectComponents 通过 DataComponents 流转。
	 * 放置时通过 BLOCK_ENTITY_DATA 组件自动调用 loadAdditional 恢复。
	 * <p>
	 * Bug 4修复：BLOCK_ENTITY_DATA 组件要求 NBT 顶层包含 id 字段（方块实体类型注册键），
	 * 通过 BlockEntity.addEntityType 添加。
	 * <p>
	 * 模块 3 Bug 1 修复：在 {@link #writeApiaryStateTo} 之外追加序列化产物输出槽/蜂笼输入槽/
	 * 蜂笼输出槽/能量槽，作为 MEK ITEM_CONTAINER 组件的冗余备份，确保 collectComponents 不完整
	 * （如 PB 升级槽位未注册到 InventorySlotHolder）或镐子破坏路径下机器方块内保留全部数据。
	 * 这些键仅在拆卸/破坏路径写入，不写入存档（存档由 MEK ITEM_CONTAINER 保存）。
	 *
	 * @param provider 注册表访问器
	 * @return 包含自定义数据的 NBT
	 */
	@NotNull
	CompoundTag saveCustomData(@NotNull HolderLookup.Provider provider) {
		CompoundTag nbt = new CompoundTag();
		writeApiaryStateTo(nbt, provider);
		// 保存 AE2 per-tile 输出开关，避免扳手拆卸后丢失用户设置
		tile.saveAe2PerTileState(nbt);
		for (var component : tile.getComponents()) component.write(nbt, provider);
		// 模块 3 Bug 1：冗余序列化 4 类槽位到自定义 NBT，作为 ITEM_CONTAINER 备份
		writeDropSlotsToNbt(nbt, provider);
		// Bug 4修复：在NBT顶层添加方块实体类型注册键id字段，通过CODEC_WITH_ID验证
		BlockEntity.addEntityType(nbt, tile.getType());
		return nbt;
	}

	/**
	 * 序列化镐子破坏/扳手拆卸需要保留的槽位到自定义 NBT — 供 {@link #saveCustomData} 调用
	 * <br/>
	 * 模块 3 Bug 1：原 {@link #writeApiaryStateTo} 仅保存蜜蜂槽/喂食槽/PB升级/流体罐/outputBuffer，
	 * 缺失产物输出槽/蜂笼输入槽/蜂笼输出槽/能量槽的序列化。
	 * 通过独立键保存为 MEK ITEM_CONTAINER 组件的冗余备份，{@link #loadApiaryState} 反序列化时
	 * 优先从此处恢复（向后兼容：旧存档无此键时跳过，由 MEK ITEM_CONTAINER 接管恢复）。
	 *
	 * @param nbt      目标 NBT 标签
	 * @param provider 注册表访问器
	 */
	private void writeDropSlotsToNbt(@NotNull CompoundTag nbt, @NotNull HolderLookup.Provider provider) {
		// 产物输出槽列表（ListTag，每个元素为 BasicInventorySlot.serializeNBT 的结果）
		ListTag outputList = new ListTag();
		for (BasicInventorySlot slot : tile.getOutputSlots()) {
			outputList.add(slot.serializeNBT(provider));
		}
		nbt.put(NBT_KEY_DROP_OUTPUT_SLOTS, outputList);
		// 蜂笼输入槽
		nbt.put(NBT_KEY_DROP_CAGE_IN_SLOT, tile.getCageInSlot().serializeNBT(provider));
		// 蜂笼输出槽
		nbt.put(NBT_KEY_DROP_CAGE_OUT_SLOT, tile.getCageOutSlot().serializeNBT(provider));
		nbt.put(NBT_KEY_DROP_GENE_TREAT_SLOT, tile.getGeneTreatSlot().serializeNBT(provider));
		// 能量槽
		nbt.put(NBT_KEY_DROP_ENERGY_SLOT, tile.getEnergySlot().serializeNBT(provider));
	}

	// ===== ItemTierInstaller 升级数据 =====

	/**
	 * 构建升级数据 — 保存蜂箱完整状态供 ItemTierInstaller 升级时流转
	 * <br/>
	 * 返回 {@link ApiaryUpgradeData}（非标准 MachineUpgradeData），
	 * 确保蜜蜂槽、喂食槽、PB升级、流体罐、蜂笼输出槽等蜂箱特有状态不丢失。
	 * <p>
	 * sorting 参数由调用方通过模板方法 {@link TileEntityMekApiary#getSortingForUpgradeData}
	 * 提供：基础版蜂箱传 false，工厂版传 {@code isSorting()}，避免工厂子类重复实现本方法。
	 *
	 * @param provider 注册表访问器
	 * @param redstone 红石控制状态（父类 protected 字段，boolean 类型）
	 * @param sorting  排序开关状态（基础版为 false，工厂版为 isSorting()）
	 * @return 包含完整蜂箱状态的升级数据
	 */
	@NotNull
	ApiaryUpgradeData buildUpgradeData(HolderLookup.Provider provider, boolean redstone, boolean sorting) {
		if (upgradeRecovery.blocked()) {
			throw new IllegalStateException("Previous apiary upgrade requires settlement");
		}
		CompoundTag sourceSnapshot = tile.saveWithFullMetadata(provider);
		sourceSnapshot.remove(ApiaryUpgradeRecovery.NBT_KEY);
		List<mekanism.api.inventory.IInventorySlot> inputSlots =
				List.of(tile.getCageInSlot(), tile.getGeneTreatSlot());
		List<mekanism.api.inventory.IInventorySlot> outputSlots = new ArrayList<>(tile.getOutputSlots());

		// 模块 3 Bug 2：深拷贝产物输出槽 ItemStack，独立于父类 outputSlots 引用列表
		// 防止 setRemoved 清空槽位后引用指向空栈导致升级数据丢失
		// O(N) 复杂度可接受（N=输出槽数，最多 18）
		List<ItemStack> outputItems = new ArrayList<>(outputSlots.size());
		for (mekanism.api.inventory.IInventorySlot slot : outputSlots) {
			outputItems.add(slot.getStack().copy());
		}

		CompoundTag beeSlotsNbt = new CompoundTag();
		tile.getSlotManager().saveBeeSlots(beeSlotsNbt);

		CompoundTag feederSlotsNbt = new CompoundTag();
		tile.feederSlotManager.saveFeederSlots(feederSlotsNbt, provider);

		CompoundTag pbUpgradeCountsNbt = new CompoundTag();
		tile.pbUpgradeHandler.savePbUpgradeCounts(pbUpgradeCountsNbt);

		CompoundTag pbUpgradeInputNbt = tile.getPbUpgradeInputSlot().serializeNBT(provider);
		CompoundTag pbUpgradeOutputNbt = tile.getPbUpgradeOutputSlot().serializeNBT(provider);

		CompoundTag fluidNbt = new CompoundTag();
		FluidStack fluid = tile.getFluidTank().getFluid();
		if (!fluid.isEmpty()) fluidNbt.put("Fluid", fluid.save(provider));
		FluidStack pendingTemplate = tile.getPendingHoneyFluidTemplate();
		long pendingAmount = tile.getPendingHoneyFluidAmount();
		if (pendingAmount > 0 && pendingTemplate != null && !pendingTemplate.isEmpty()) {
			fluidNbt.putLong(NBT_KEY_PENDING_FLUID_AMOUNT, pendingAmount);
			fluidNbt.put(NBT_KEY_PENDING_FLUID, pendingTemplate.save(provider));
		}

		// 蜂笼输出槽序列化（独立于产物输出槽）
		CompoundTag cageOutSlotNbt = tile.getCageOutSlot().serializeNBT(provider);

		// 修复（升级物品丢失）：蜂笼输入槽/能量槽做 NBT 快照、输出缓冲区做 NBT 快照。
		// getUpgradeData 之后 saveAllItemsForDrop 会清空旧方块全部槽位与缓冲区，
		// 父类 inputSlots/energySlot 只是旧槽位引用，恢复时必须从快照读取。
		CompoundTag cageInSlotNbt = tile.getCageInSlot().serializeNBT(provider);
		CompoundTag energySlotNbt = tile.getEnergySlot().serializeNBT(provider);
		CompoundTag outputBufferNbt = tile.getOutputBuffer().save(provider);

		// 读取 AE2 per-tile 输出开关（AE2 未加载时默认 false，避免保留无意义的开关状态）
		boolean aeItemOutputEnabled = Ae2IntegrationLoader.isAe2Loaded()
				&& tile.productivebeesgenesis$isAeItemOutputEnabled();
		boolean aeFluidOutputEnabled = Ae2IntegrationLoader.isAe2Loaded()
				&& tile.productivebeesgenesis$isAeFluidOutputEnabled();

		ApiaryUpgradeData data = new ApiaryUpgradeData(provider, redstone, tile.getControlType(),
				tile.getEnergyContainer(), new int[]{tile.getOperatingTicks()}, tile.getEnergySlot(),
				inputSlots, outputSlots, sorting, tile.getComponents(),
				beeSlotsNbt, feederSlotsNbt, pbUpgradeCountsNbt,
				pbUpgradeInputNbt, pbUpgradeOutputNbt,
				fluidNbt, cageOutSlotNbt, outputItems,
				cageInSlotNbt, energySlotNbt, outputBufferNbt, tile.getSelectedBeeSlot(),
				aeItemOutputEnabled, aeFluidOutputEnabled, tile.isDirectEjectEnabled(),
				tile.isDirectAeOutputEnabled(), tile.isCentrifugePriorityEnabled(),
				tile.isFeederConversionEnabled(), tile.isDirectContainerOutputEnabled(),
				tile.getGeneTreatSlot().serializeNBT(provider), tile.getGeneTreatRestock().save(provider));
		data.sourceSnapshot = sourceSnapshot.copy();
		data.source = tile;
		data.invalidFluidData = invalidFluidData == null ? null : invalidFluidData.copy();
		data.aePerTileState = new CompoundTag();
		tile.ae2HostAdapter().savePerTileState(data.aePerTileState);
		data.aePendingState = new CompoundTag();
		tile.ae2HostAdapter().savePendingItems(data.aePendingState);
		return data;
	}

	enum UpgradeResult {
		NOT_HANDLED,
		APPLIED,
		RETAINED
	}

	/** 来源快照不是可重放命令；只有完整恢复并认领资源后才报告成功。 */
	UpgradeResult applyUpgradeData(HolderLookup.Provider provider, @NotNull IUpgradeData upgradeData) {
		if (!(upgradeData instanceof ApiaryUpgradeData data)) {
			return UpgradeResult.NOT_HANDLED;
		}
		if (data.attempted || upgradeRecovery.blocked()) {
			return UpgradeResult.RETAINED;
		}
		CompoundTag snapshot = data.sourceSnapshot;
		if (snapshot == null) {
			snapshot = legacyUpgradeSnapshot(data, provider);
		}
		if (data.source != null && data.source != tile && data.source.getLevel() != null
				&& !data.source.isRemoved()) {
			throw new IllegalStateException("Apiary upgrade source is still live");
		}
		data.attempted = true;
		upgradeRecovery.begin(data.request, snapshot, "machine");
		try {
			if (data.source != null && data.source != tile && data.source.upgradeRecovery().blocked()) {
				data.source.upgradeRecovery().transferred(data.request);
			}
			tile.setRedstoneControl(data.redstone);
			tile.setControlType(data.controlType);
			tile.getEnergyContainer().setEnergy(data.capturedEnergy);
			if (data.energySlotNbt != null) {
				// 快照恢复（修复：父类 energySlot 引用已被 saveAllItemsForDrop 清空）
				tile.getEnergySlot().deserializeNBT(provider, data.energySlotNbt);
			} else {
				// 旧版本升级数据回退
				tile.getEnergySlot().setStack(data.energySlot.getStack().copy());
			}
			if (data.progress.length > 0) {
				tile.callSetOperatingTicks(data.progress[0]);
			}
			if (data.cageInSlotNbt != null) {
				// 快照恢复（修复：父类 inputSlots 引用已被 saveAllItemsForDrop 清空）
				tile.getCageInSlot().deserializeNBT(provider, data.cageInSlotNbt);
			} else if (!data.inputSlots.isEmpty()) {
				// 旧版本升级数据回退
				tile.getCageInSlot().deserializeNBT(provider, data.inputSlots.get(0).serializeNBT(provider));
			}
			upgradeRecovery.stage("output_slots");
			List<BasicInventorySlot> currentOutputs = tile.getOutputSlots();
			// 模块 3 Bug 2：优先从 outputItems 深拷贝列表恢复（防止旧方块 setRemoved 后 outputSlots 引用指向空栈）
			// 向后兼容：outputItems 为 null 时（旧版本升级数据）回退到 data.outputSlots 路径
			if (data.outputItems != null) {
				for (int i = 0; i < data.outputItems.size() && i < currentOutputs.size(); i++) {
					// outputItems 已是深拷贝，再次 copy 防止新方块状态联动旧方块残留引用（安全冗余）
					currentOutputs.get(i).setStack(data.outputItems.get(i).copy());
				}
			} else {
				for (int i = 0; i < data.outputSlots.size() && i < currentOutputs.size(); i++) {
					// .copy() 防止共享 ItemStack 引用导致新旧方块状态联动
					currentOutputs.get(i).setStack(data.outputSlots.get(i).getStack().copy());
				}
			}
			int componentIndex = 0;
			for (ITileComponent component : tile.getComponents()) {
				upgradeRecovery.stage("component/" + componentIndex);
				componentIndex++;
				component.read(data.components, provider);
			}
			upgradeRecovery.stage("bee_slots");
			// 恢复蜂箱特有数据
			// PB 升级槽位与数量均按快照恢复；当前配置上限仅限制后续安装。
			tile.getSlotManager().loadBeeSlots(data.beeSlotsNbt);
			upgradeRecovery.stage("feeder_slots");
			tile.feederSlotManager.loadFeederSlots(data.feederSlotsNbt, provider);
			upgradeRecovery.stage("pb_upgrades");
			tile.getPbUpgradeInputSlot().deserializeNBT(provider, data.pbUpgradeInputNbt);
			tile.getPbUpgradeOutputSlot().deserializeNBT(provider, data.pbUpgradeOutputNbt);
			tile.pbUpgradeHandler.loadPbUpgradeCounts(data.pbUpgradeCountsNbt, provider);
			// 修复（升级物品丢失）：恢复产物溢出缓冲区（saveAllItemsForDrop 已 clear，必须从快照恢复）
			upgradeRecovery.stage("paid_output");
			if (data.outputBufferNbt != null) {
				tile.getOutputBuffer().load(provider, data.outputBufferNbt);
			}
			upgradeRecovery.stage("fluid");
			loadFluidData(data.fluidNbt, provider);
			if (data.invalidFluidData != null) loadFluidData(data.invalidFluidData, provider);
			upgradeRecovery.stage("cage_and_restock");
			// 恢复蜂笼输出槽
			tile.getCageOutSlot().deserializeNBT(provider, data.cageOutSlotNbt);
			if (data.geneTreatSlotNbt != null) {
				tile.getGeneTreatSlot().deserializeNBT(provider, data.geneTreatSlotNbt);
			}
			if (data.geneTreatRestockNbt != null) {
				tile.getGeneTreatRestock().load(data.geneTreatRestockNbt, provider);
			}
			// 恢复选中蜜蜂槽（边界检查，超出当前槽位数量时重置为未选择）
			int maxBeeSlot = tile.getBeeSlotCount();
			if (data.selectedBeeSlot >= 0 && data.selectedBeeSlot < maxBeeSlot) {
				tile.setSelectedBeeSlot(data.selectedBeeSlot);
			} else {
				tile.setSelectedBeeSlot(-1);
			}
			upgradeRecovery.stage("ae_state");
			if (data.aePerTileState != null) {
				tile.ae2HostAdapter().loadPerTileState(data.aePerTileState.copy());
			} else if (Ae2IntegrationLoader.isAe2Loaded()) {
				tile.productivebeesgenesis$setAeItemOutputEnabled(data.aeItemOutputEnabled);
				tile.productivebeesgenesis$setAeFluidOutputEnabled(data.aeFluidOutputEnabled);
			}
			tile.setDirectEjectEnabled(data.directEjectEnabled);
			if (data.aePendingState != null) {
				tile.ae2HostAdapter().loadPendingItems(data.aePendingState.copy());
			}
			tile.setDirectAeOutputEnabled(data.directAeOutputEnabled);
			tile.setCentrifugePriorityEnabled(data.centrifugePriorityEnabled);
			tile.setFeederConversionEnabled(data.feederConversionEnabled);
			tile.setDirectContainerOutputEnabled(data.directContainerOutputEnabled);
			// 修复 MEDIUM-2: 显式恢复 SORTING 字段（模板方法,基础蜂箱为 no-op,工厂版重写设置 sorting）
			tile.setSortingFromUpgradeData(data.sorting);
			upgradeRecovery.stage("resource_claim");
			if (data.resourceUpgrade != null) {
				data.resourceUpgrade.apply(tile);
			}
			upgradeRecovery.complete();
			return UpgradeResult.APPLIED;
		} catch (RuntimeException | LinkageError failure) {
			upgradeRecovery.fail(failure);
			DevLog.error("蜂箱升级已暂停，完整来源快照保管于目标方块，请求=" + data.request
					+ "，阶段=" + upgradeRecovery.phase(), failure);
			return UpgradeResult.RETAINED;
		}
	}

	private static CompoundTag legacyUpgradeSnapshot(ApiaryUpgradeData data, HolderLookup.Provider provider) {
		CompoundTag snapshot = new CompoundTag();
		snapshot.putBoolean("redstone", data.redstone);
		snapshot.putString("control", data.controlType.name());
		snapshot.putLong("energy", data.capturedEnergy);
		snapshot.putIntArray("progress", data.progress.clone());
		snapshot.putBoolean("sorting", data.sorting);
		snapshot.put("components", data.components.copy());
		snapshot.put("bee_slots", data.beeSlotsNbt.copy());
		snapshot.put("feeder_slots", data.feederSlotsNbt.copy());
		snapshot.put("pb_counts", data.pbUpgradeCountsNbt.copy());
		snapshot.put("pb_input", data.pbUpgradeInputNbt.copy());
		snapshot.put("pb_output", data.pbUpgradeOutputNbt.copy());
		snapshot.put("fluid", data.invalidFluidData == null ? data.fluidNbt.copy() : data.invalidFluidData.copy());
		snapshot.put("cage_out", data.cageOutSlotNbt.copy());
		CompoundTag cage = data.inputSlots.isEmpty() ? new CompoundTag() : data.inputSlots.getFirst().serializeNBT(provider);
		snapshot.put("cage_in", data.cageInSlotNbt == null ? cage : data.cageInSlotNbt.copy());
		snapshot.put("energy_item", data.energySlotNbt == null
				? data.energySlot.serializeNBT(provider) : data.energySlotNbt.copy());
		ListTag outputs = new ListTag();
		List<ItemStack> items = data.outputItems == null
				? data.outputSlots.stream().map(slot -> slot.getStack().copy()).toList() : data.outputItems;
		for (ItemStack item : items) {
			outputs.add(item.saveOptional(provider));
		}
		snapshot.put("outputs", outputs);
		if (data.outputBufferNbt != null) snapshot.put("paid_output", data.outputBufferNbt.copy());
		if (data.geneTreatSlotNbt != null) snapshot.put("gene_treat", data.geneTreatSlotNbt.copy());
		if (data.geneTreatRestockNbt != null) snapshot.put("restock", data.geneTreatRestockNbt.copy());
		if (data.aePerTileState != null) snapshot.put("ae_state", data.aePerTileState.copy());
		if (data.aePendingState != null) snapshot.put("ae_pending", data.aePendingState.copy());
		snapshot.putInt("selected_bee", data.selectedBeeSlot);
		snapshot.putBoolean("ae_item_output", data.aeItemOutputEnabled);
		snapshot.putBoolean("ae_fluid_output", data.aeFluidOutputEnabled);
		snapshot.putBoolean("direct_eject", data.directEjectEnabled);
		snapshot.putBoolean("direct_ae_output", data.directAeOutputEnabled);
		snapshot.putBoolean("centrifuge_priority", data.centrifugePriorityEnabled);
		snapshot.putBoolean("feeder_conversion", data.feederConversionEnabled);
		snapshot.putBoolean("container_output", data.directContainerOutputEnabled);
		return snapshot;
	}
}
