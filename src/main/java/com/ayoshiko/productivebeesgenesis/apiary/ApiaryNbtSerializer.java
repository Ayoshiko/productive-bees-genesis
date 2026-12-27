package com.ayoshiko.productivebeesgenesis.apiary;

import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2IntegrationLoader;
import com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankNbtCodec;
import com.ayoshiko.productivebeesgenesis.port.ForgeNbt;
import com.ayoshiko.productivebeesgenesis.util.DevLog;
import com.ayoshiko.productivebeesgenesis.util.ForgeFluidStacks;
import mekanism.api.DataHandlerUtils;
import mekanism.api.NBTConstants;
import mekanism.common.inventory.slot.BasicInventorySlot;
import mekanism.common.tile.component.ITileComponent;
import mekanism.common.upgrade.IUpgradeData;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fluids.FluidStack;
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
	private Tag invalidNativeTanks;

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
		if (invalidNativeTanks != null) {
			// Neither the parent's narrowed tank index nor the legacy copy can replace the original evidence.
			nbt.put(NBTConstants.FLUID_TANKS, invalidNativeTanks.copy());
			if (invalidFluidData != null) nbt.put(NBT_KEY_APIARY_FLUID, invalidFluidData.copy());
		} else if (invalidFluidData != null) {
			nbt.put(NBT_KEY_APIARY_FLUID, invalidFluidData.copy());
			if (tile.getFluidTank().isEmpty()) {
				// A legacy over-capacity tank may await its first recovery tick. Do not create an empty second owner.
				nbt.remove(NBTConstants.FLUID_TANKS);
			} else if (!nbt.contains(NBTConstants.FLUID_TANKS)) {
				nbt.put(NBTConstants.FLUID_TANKS, DataHandlerUtils.writeContainers(tile.getFluidTanks(null)));
			}
		} else {
			CompoundTag fluidNbt = saveFluidData();
			if (!fluidNbt.isEmpty()) nbt.put(NBT_KEY_APIARY_FLUID, fluidNbt);
		}
		// F4: 序列化产物溢出缓冲区（非空时写入，向后兼容旧存档）
		CompoundTag bufferTag = tile.getOutputBuffer().save(provider);
		if (!bufferTag.isEmpty()) {
			nbt.put(ApiaryOutputBuffer.nbtKey(), bufferTag);
		}
	}

	private CompoundTag saveFluidData() {
		CompoundTag data = new CompoundTag();
		FluidStack fluid = tile.getFluidTank().getFluid();
		// Forge 的 writeToNBT 会复用栈内部 Tag，罐的可变标签不能随快照流转。
		if (!fluid.isEmpty()) data.put("Fluid", fluid.copy().writeToNBT(new CompoundTag()));
		long pending = tile.getPendingHoneyFluidAmount();
		if (pending > 0) {
			// 这个 getter 已返回独立的单毫桶模板。
			FluidStack template = tile.getPendingHoneyFluidTemplate();
			if (template != null && !template.isEmpty()) {
				data.putLong(NBT_KEY_PENDING_FLUID_AMOUNT, pending);
				data.put(NBT_KEY_PENDING_FLUID, template.writeToNBT(new CompoundTag()));
			}
		}
		return data;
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
		loadFluidData(nbt.get(NBT_KEY_APIARY_FLUID), nbt.get(NBTConstants.FLUID_TANKS));
		// 完整快照缺少积压字段也要重置恢复进度，避免沿用同一实例上一次核验的结果。
		tile.getOutputBuffer().loadRaw(provider, nbt.get(ApiaryOutputBuffer.nbtKey()));
	}

	/** Mekanism 10.4 reads a byte index and accepts repeated entries. Validate the original even
	 * when there is no legacy honey copy. A capacity change is recoverable and is handled separately. */
	private boolean matchesNativeHoney(Tag physical, Tag raw) {
		if (!(physical instanceof ListTag entries)) return false;
		var tank = tile.getFluidTank();
		if (entries.isEmpty()) {
			return tank.isEmpty() && !(raw instanceof CompoundTag legacy && legacy.contains("Fluid"));
		}
		return entries.size() == 1 && !tank.isEmpty() && tank.isFluidValid(tank.getFluid())
				&& MultiFluidTankNbtCodec.matchesNativeEntry(entries.getCompound(0), 0,
					tank.getFluid().writeToNBT(new CompoundTag()));
	}

	private void loadFluidData(Tag raw, Tag physical) {
		invalidFluidData = null;
		invalidNativeTanks = null;
		tile.setPendingHoneyFluid(0L, null);
		if (physical != null && !matchesNativeHoney(physical, raw)) {
			invalidNativeTanks = physical.copy();
			invalidFluidData = raw == null ? null : raw.copy();
			return;
		}
		if (raw == null) return;
		try {
			// 放置物品时 Mekanism 也会恢复储罐。等加载结束后再拆分同一份超容量库存。
			if (!restoreFluidData(raw, false)) invalidFluidData = raw.copy();
		} catch (RuntimeException | LinkageError failure) {
			invalidFluidData = raw.copy();
			DevLog.warn("nbt_serialize", "蜂箱 {} 流体原始数据已保管，停止覆盖: {}", tile.getBlockPos(), failure.getMessage());
		}
	}

	private boolean restoreFluidData(Tag raw, boolean afterLoad) {
		var tank = tile.getFluidTank();
		FluidStack stored = tank.getFluid();
		long pending = 0;
		FluidStack template = FluidStack.EMPTY;
		if (raw == null) {
			// 只有 Mekanism 原生库存的旧存档，或物品放置后才写入的储罐。
			pending = tile.getPendingHoneyFluidAmount();
			if (pending > 0) template = tile.getPendingHoneyFluidTemplate();
		} else {
			if (!(raw instanceof CompoundTag data)
					|| !Set.of("Fluid", NBT_KEY_PENDING_FLUID_AMOUNT, NBT_KEY_PENDING_FLUID).containsAll(data.getAllKeys())) {
				throw new IllegalArgumentException("Invalid apiary fluid data");
			}
			if (data.contains("Fluid")) {
				stored = readHoney(data, "Fluid");
				if (!tank.isEmpty() && !ForgeFluidStacks.matches(tank.getFluid(), stored)) {
					throw new IllegalStateException("Conflicting apiary tank snapshots");
				}
			}
			if (data.contains(NBT_KEY_PENDING_FLUID_AMOUNT) || data.contains(NBT_KEY_PENDING_FLUID)) {
				if (!data.contains(NBT_KEY_PENDING_FLUID_AMOUNT, Tag.TAG_LONG)
						|| data.getLong(NBT_KEY_PENDING_FLUID_AMOUNT) <= 0) {
					throw new IllegalArgumentException("Invalid pending fluid");
				}
				pending = data.getLong(NBT_KEY_PENDING_FLUID_AMOUNT);
				template = readHoney(data, NBT_KEY_PENDING_FLUID);
			}
		}
		int excess = stored.getAmount() - tank.getCapacity();
		if (excess > 0) {
			if (!tank.isFluidValid(stored) || pending > 0 && !ForgeFluidStacks.isSameFluid(stored, template)) {
				throw new IllegalArgumentException("Conflicting pending honey tags");
			}
			long combined = Math.addExact(pending, excess);
			if (!afterLoad) {
				if (tank.isEmpty()) return false;
				// 物品可能在放置前取过液，首次服务端更新只拆分最终的罐内余量。
				tile.setPendingHoneyFluid(pending, template);
				return true;
			}
			verifyTankReceipt(stored);
			pending = combined;
			template = stored;
			stored = ForgeFluidStacks.copyWithAmount(stored, tank.getCapacity());
		}
		// 本字段是已有库存的兼容快照；全部成功后才恢复，不追加第二份。
		if (!stored.isEmpty() && !ForgeFluidStacks.matches(tank.getFluid(), stored)) tank.setStack(stored);
		tile.setPendingHoneyFluid(pending, template);
		return true;
	}

	private void verifyTankReceipt(FluidStack stored) {
		OutputCustody custody = OutputCustody.of(tile);
		if (custody.localOutputBlocked() || custody.localFluidBlocked(0)) {
			custody.retryDecode(tile.getLevel().registryAccess());
		}
		if (!custody.localOutputBlocked() && custody.localFluidBlocked(0)) {
			// 必须按拆分前的数量核验，未进入罐的余量仍归原记录。
			custody.localFluid(0).verifyLocalFluidReceipt(() -> stored);
		}
		if (custody.localOutputBlocked() || custody.localFluidBlocked(0)) {
			throw new IllegalStateException("Apiary fluid handoff is unresolved");
		}
	}

	private FluidStack readHoney(CompoundTag data, String key) {
		if (!(data.get(key) instanceof CompoundTag encoded) || !encoded.contains("FluidName", Tag.TAG_STRING)
				|| !encoded.contains("Amount", Tag.TAG_INT) || encoded.contains("Tag") && !encoded.contains("Tag", Tag.TAG_COMPOUND)
				|| !Set.of("FluidName", "Amount", "Tag").containsAll(encoded.getAllKeys())) {
			throw new IllegalArgumentException("Invalid apiary fluid stack: " + key);
		}
		FluidStack stack = ForgeNbt.readFluid(encoded).orElseThrow();
		if (!tile.getFluidTank().isFluidValid(stack)) throw new IllegalArgumentException("Invalid apiary honey: " + key);
		return stack;
	}

	boolean hasInvalidFluidData() {
		var tank = tile.getFluidTank();
		return invalidNativeTanks != null || invalidFluidData != null || tank.getFluidAmount() > tank.getCapacity();
	}

	boolean canUpgradeInventory() {
		return invalidNativeTanks == null && !tile.machineInventory().blocked() && !upgradeRecovery.blocked();
	}

	boolean retryInvalidFluidData() {
		// A malformed native record requires an intact reload. Retrying the legacy side alone would discard it.
		if (invalidNativeTanks != null || !hasInvalidFluidData()) return false;
		try {
			restoreFluidData(invalidFluidData, true);
		} catch (RuntimeException | LinkageError failure) {
			DevLog.warn("nbt_serialize", "蜂箱 {} 流体恢复未完成，保留原始数据: {}", tile.getBlockPos(), failure.getMessage());
			return false;
		}
		invalidFluidData = null;
		tile.setChanged();
		return true;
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
		for (var component : tile.getComponents()) component.write(nbt);
		// 模块 3 Bug 1：冗余序列化 4 类槽位到自定义 NBT，作为 ITEM_CONTAINER 备份
		writeDropSlotsToNbt(nbt, provider);
		tile.machineInventory().save(tile, nbt);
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
			outputList.add(slot.serializeNBT());
		}
		nbt.put(NBT_KEY_DROP_OUTPUT_SLOTS, outputList);
		// 蜂笼输入槽
		nbt.put(NBT_KEY_DROP_CAGE_IN_SLOT, tile.getCageInSlot().serializeNBT());
		// 蜂笼输出槽
		nbt.put(NBT_KEY_DROP_CAGE_OUT_SLOT, tile.getCageOutSlot().serializeNBT());
		nbt.put(NBT_KEY_DROP_GENE_TREAT_SLOT, tile.getGeneTreatSlot().serializeNBT());
		// 能量槽
		nbt.put(NBT_KEY_DROP_ENERGY_SLOT, tile.getEnergySlot().serializeNBT());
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
		if (!canUpgradeInventory()) {
			throw new IllegalStateException("Apiary inventory or previous upgrade requires settlement");
		}
		CompoundTag sourceSnapshot = tile.saveWithFullMetadata();
		sourceSnapshot.remove(ApiaryUpgradeRecovery.NBT_KEY);
		List<mekanism.api.inventory.IInventorySlot> inputSlots =
				List.of(tile.getCageInSlot(), tile.getGeneTreatSlot());
		List<mekanism.api.inventory.IInventorySlot> outputSlots = new ArrayList<>(tile.getOutputSlots());

		// 模块 3 Bug 2：深拷贝产物输出槽 ItemStack，独立于父类 outputSlots 引用列表
		// 防止 setRemoved 清空槽位后引用指向空栈导致升级数据丢失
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

		CompoundTag pbUpgradeInputNbt = tile.getPbUpgradeInputSlot().serializeNBT();
		CompoundTag pbUpgradeOutputNbt = tile.getPbUpgradeOutputSlot().serializeNBT();

		CompoundTag fluidNbt = saveFluidData();

		// 蜂笼输出槽序列化（独立于产物输出槽）
		CompoundTag cageOutSlotNbt = tile.getCageOutSlot().serializeNBT();

		// 修复（升级物品丢失）：蜂笼输入槽/能量槽做 NBT 快照、输出缓冲区做 NBT 快照。
		// getUpgradeData 之后 saveAllItemsForDrop 会清空旧方块全部槽位与缓冲区，
		// 父类 inputSlots/energySlot 只是旧槽位引用，恢复时必须从快照读取。
		CompoundTag cageInSlotNbt = tile.getCageInSlot().serializeNBT();
		CompoundTag energySlotNbt = tile.getEnergySlot().serializeNBT();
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
				tile.getGeneTreatSlot().serializeNBT(), tile.getGeneTreatRestock().save(provider));
		data.sourceSnapshot = sourceSnapshot.copy();
		data.source = tile;
		data.invalidFluidData = invalidFluidData == null ? null : invalidFluidData.copy();

        data.aePerTileState=new CompoundTag();
        tile.ae2HostAdapter().savePerTileState(data.aePerTileState);
        data.aePendingState=new CompoundTag();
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
			tile.setRedstonePowered(data.redstone);
			tile.setControlType(data.controlType);
			tile.getEnergyContainer().setEnergy(data.capturedEnergy);
			if (data.energySlotNbt != null) {
				// 快照恢复（修复：父类 energySlot 引用已被 saveAllItemsForDrop 清空）
				tile.getEnergySlot().deserializeNBT(data.energySlotNbt);
			} else {
				// 旧版本升级数据回退
				tile.getEnergySlot().setStack(data.energySlot.getStack().copy());
			}
			if (data.progress.length > 0) {
				tile.callSetOperatingTicks(data.progress[0]);
			}
			if (data.cageInSlotNbt != null) {
				// 快照恢复（修复：父类 inputSlots 引用已被 saveAllItemsForDrop 清空）
				tile.getCageInSlot().deserializeNBT(data.cageInSlotNbt);
			} else if (!data.inputSlots.isEmpty()) {
				// 旧版本升级数据回退
				tile.getCageInSlot().deserializeNBT(data.inputSlots.get(0).serializeNBT());
			}
			int componentIndex = 0;
			for (ITileComponent component : tile.getComponents()) {
				upgradeRecovery.stage("component/" + componentIndex);
				componentIndex++;
				component.read(data.components);
			}
			upgradeRecovery.stage("output_slots");
			List<BasicInventorySlot> currentOutputs = tile.getOutputSlots();
			List<ItemStack> saved = data.outputItems != null ? data.outputItems
					: data.outputSlots.stream().map(slot -> slot.getStack()).toList();
			List<ItemStack> layout = ApiaryUpgradeOutput.plan(saved, currentOutputs, OutputCustody.of(tile));
			if (layout == null) throw new IllegalStateException("Apiary output does not fit the upgraded machine");
			for (int i = 0; i < layout.size(); i++) {
				currentOutputs.get(i).setStack(layout.get(i));
			}
			upgradeRecovery.stage("bee_slots");
			// 恢复蜂箱特有数据
			// PB 升级槽位与数量均按快照恢复；当前配置上限仅限制后续安装。
			tile.getSlotManager().loadBeeSlots(data.beeSlotsNbt);
			upgradeRecovery.stage("feeder_slots");
			tile.feederSlotManager.loadFeederSlots(data.feederSlotsNbt, provider);
			upgradeRecovery.stage("pb_upgrades");
			tile.getPbUpgradeInputSlot().deserializeNBT(data.pbUpgradeInputNbt);
			tile.getPbUpgradeOutputSlot().deserializeNBT(data.pbUpgradeOutputNbt);
			tile.pbUpgradeHandler.loadPbUpgradeCounts(data.pbUpgradeCountsNbt, provider);
			// 修复（升级物品丢失）：恢复产物溢出缓冲区（saveAllItemsForDrop 已 clear，必须从快照恢复）
			upgradeRecovery.stage("paid_output");
			if (data.outputBufferNbt != null) {
				tile.getOutputBuffer().load(provider, data.outputBufferNbt);
			}
			upgradeRecovery.stage("fluid");
			loadFluidData(data.fluidNbt, null);
			if (data.invalidFluidData != null) loadFluidData(data.invalidFluidData, null);
			upgradeRecovery.stage("cage_and_restock");
			// 恢复蜂笼输出槽
			tile.getCageOutSlot().deserializeNBT(data.cageOutSlotNbt);
			if (data.geneTreatSlotNbt != null) {
				tile.getGeneTreatSlot().deserializeNBT(data.geneTreatSlotNbt);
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
		snapshot.putString("energy", data.capturedEnergy.toString());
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
		CompoundTag cage = data.inputSlots.isEmpty() ? new CompoundTag() : data.inputSlots.get(0).serializeNBT();
		snapshot.put("cage_in", data.cageInSlotNbt == null ? cage : data.cageInSlotNbt.copy());
		snapshot.put("energy_item", data.energySlotNbt == null
				? data.energySlot.serializeNBT() : data.energySlotNbt.copy());
		ListTag outputs = new ListTag();
		List<ItemStack> items = data.outputItems == null
				? data.outputSlots.stream().map(slot -> slot.getStack().copy()).toList() : data.outputItems;
		for (ItemStack item : items) {
			outputs.add(ForgeNbt.save(item, provider));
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
