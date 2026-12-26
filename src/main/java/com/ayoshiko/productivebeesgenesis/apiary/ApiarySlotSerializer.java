package com.ayoshiko.productivebeesgenesis.apiary;

import com.ayoshiko.productivebeesgenesis.util.DevLog;
import mekanism.common.inventory.container.MekanismContainer;
import mekanism.common.inventory.container.sync.SyncableBoolean;
import mekanism.common.inventory.container.sync.SyncableItemStack;
import mekanism.common.inventory.container.sync.SyncableEnum;
import mekanism.common.inventory.container.sync.SyncableFloat;
import mekanism.common.inventory.container.sync.SyncableInt;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;

/**
	 * 蜜蜂槽序列化器
	 * <br/>
	 * 从 {@link ApiarySlotManager} 拆分，负责蜜蜂槽数组的 NBT 持久化与客户端网络同步：
	 * <ul>
	 *   <li>{@link #saveBeeSlots} / {@link #loadBeeSlots} — 存档序列化/反序列化</li>
	 *   <li>{@link #addContainerTrackers} — 容器追踪器同步蜜蜂状态到客户端</li>
	 * </ul>
	 * <p>
	 * 通过组合关系持有 {@link ApiarySlotManager} 引用，访问蜜蜂槽数组。
	 * 无法完整解码的原标签由本实例保管，恢复前不写入新蜜蜂。
	 * <p>
	 * 每个打开的菜单独立保管用于 Mekanism 数据同步的蜜蜂快照。
	 */
public class ApiarySlotSerializer {

	/** NBT key — 蜜蜂槽数组（带模组前缀避免冲突） */
	public static final String NBT_KEY_BEE_SLOTS = "productivebeesgenesis_apiary_bee_slots";

	/** 所属槽位管理器 — 访问蜜蜂槽数组与数量 */
	private final ApiarySlotManager manager;
	private Tag invalidBeeSlots;

	/**
	 * 构造蜜蜂槽序列化器
	 *
	 * @param manager 所属槽位管理器
	 */
	ApiarySlotSerializer(ApiarySlotManager manager) {
		this.manager = manager;
	}

	// ===== NBT 序列化 =====

	/**
	 * 保存蜜蜂槽数组到 NBT
	 * <br/>
	 * 使用 ListTag 存储，每个 BeeSlot 序列化为 CompoundTag。
	 * 复用 PB 原生 Occupant 格式存储 beeData（entity_data 字段）。
	 * 空 BeeSlot 跳过以减小存档体积。
	 *
	 * @param nbt 目标 NBT 标签
	 */
	void saveBeeSlots(CompoundTag nbt) {
		if (invalidBeeSlots != null) {
			nbt.put(NBT_KEY_BEE_SLOTS, invalidBeeSlots.copy());
			return;
		}
		ListTag list = new ListTag();
		BeeSlot[] beeSlots = manager.getBeeSlots();
		int beeSlotCount = manager.getBeeSlotCount();
		for (int i = 0; i < beeSlotCount; i++) {
			BeeSlot slot = beeSlots[i];
			if (slot.isEmpty()) continue;
			CompoundTag slotNbt = new CompoundTag();
			// 保存绝对槽位索引：列表会跳过空槽压缩存储，加载时按索引还原
			// 修复：selectedBeeSlot 等绝对索引在压缩/还原后不再错位
			slotNbt.putInt("slot_index", i);
			CompoundTag beeData = slot.getBeeData();
			if (beeData != null) {
				slotNbt.put("entity_data", beeData.copy());
			}
			slotNbt.putInt("ticks_in_hive", slot.getTicksInHive());
			slotNbt.putInt("min_occupation_ticks", slot.getMinOccupationTicks());
			// 模块1修复：持久化基础最小 occupation ticks，避免 adjusted 值被回写后下一 tick 再次乘以倍率
			slotNbt.putInt("base_min_occupation_ticks", slot.getBaseMinOccupationTicks());
			slotNbt.putBoolean("has_nectar", slot.hasNectar());
			slotNbt.putString("state", slot.getState().name());
			slotNbt.putFloat("progress", slot.getProgress());
			list.add(slotNbt);
		}
		nbt.put(NBT_KEY_BEE_SLOTS, list);
	}

	/**
	 * 从 NBT 加载蜜蜂槽数组
	 * <br/>
	 * 兼容空槽位（ListTag 长度 < beeSlotCount 时，剩余槽位保持空状态）。
	 * 兼容无索引旧列表；重复索引、越界或错误类型保留完整原标签。
	 *
	 * @param nbt 源 NBT 标签
	 */
	void loadBeeSlots(CompoundTag nbt) {
		Tag raw = nbt.get(NBT_KEY_BEE_SLOTS);
		invalidBeeSlots = null;
		BeeSlot[] beeSlots = manager.getBeeSlots();
		int beeSlotCount = manager.getBeeSlotCount();
		// 先清空所有槽位，防止旧数据残留
		for (int i = 0; i < beeSlotCount; i++) {
			beeSlots[i].clear();
		}
		if (raw == null) return;
		ListTag list;
		try {
			list = validatedBeeSlots(raw, beeSlotCount);
		} catch (IllegalArgumentException e) {
			invalidBeeSlots = raw.copy();
			DevLog.warn("nbt_serialize", "蜜蜂槽原始数据已保管，停止覆盖: {}", e.getMessage());
			return;
		}
		for (int i = 0; i < list.size(); i++) {
			CompoundTag slotNbt = list.getCompound(i);
			// 优先按保存的绝对索引还原（防止压缩存储导致槽位左移、绝对索引错位）；
			// 旧存档无 slot_index 键时回退到顺序填充
			int target = slotNbt.contains("slot_index") ? slotNbt.getInt("slot_index") : i;
			BeeSlot slot = beeSlots[target];
			if (slotNbt.contains("entity_data", Tag.TAG_COMPOUND)) {
				// .copy() 防止共享 NBT 引用导致意外修改
				slot.setBeeData(slotNbt.getCompound("entity_data").copy());
			}
			slot.setTicksInHive(slotNbt.getInt("ticks_in_hive"));
			slot.setMinOccupationTicks(slotNbt.getInt("min_occupation_ticks"));
			// 模块1修复：读取基础最小 occupation ticks，含老存档迁移逻辑
			if (slotNbt.contains("base_min_occupation_ticks")) {
				// 新存档：直接读取 base 值
				slot.setBaseMinOccupationTicks(slotNbt.getInt("base_min_occupation_ticks"));
			} else {
				// 老存档迁移：无 base 字段时从 min_occupation_ticks 推断
				// 代码审查修复：上界从配置读取（默认1200），而非硬编码10000
				// 避免被bug污染的较低值（如500）被误迁移为base，导致卸载升级后无法恢复
				int upperBound = 1200; // fallback 默认值
				try {
					upperBound = com.ayoshiko.productivebeesgenesis.config.ModConfig.SERVER.apiaryProcessingTime.get();
				} catch (NullPointerException e) {
					// 配置未加载时使用默认值 1200
				}
				int oldMinTicks = slotNbt.getInt("min_occupation_ticks");
				// 仅当值在合理范围（>0 且 <=配置值）时迁移，否则设为0触发fallback到配置默认值
				slot.setBaseMinOccupationTicks((oldMinTicks > 0 && oldMinTicks <= upperBound) ? oldMinTicks : 0);
			}
			slot.setHasNectar(slotNbt.getBoolean("has_nectar"));
			slot.setState(slotNbt.contains("state") ? BeeState.valueOf(slotNbt.getString("state")) : BeeState.IDLE);
			slot.setProgress(slotNbt.getFloat("progress"));
		}
	}

	boolean hasInvalidBeeData() {
		return invalidBeeSlots != null;
	}

	boolean retryInvalidBeeData() {
		if (invalidBeeSlots == null) return false;
		CompoundTag saved = new CompoundTag();
		saved.put(NBT_KEY_BEE_SLOTS, invalidBeeSlots.copy());
		loadBeeSlots(saved);
		if (invalidBeeSlots != null) return false;
		manager.getTile().setChanged();
		return true;
	}

	/** 旧版无索引列表仍按顺序解释；重复、越界和错误类型不得覆盖另一只蜜蜂。 */
	public static ListTag validatedBeeSlots(Tag raw, int capacity) {
		if (!(raw instanceof ListTag list) || !list.isEmpty() && list.getElementType() != Tag.TAG_COMPOUND) {
			throw new IllegalArgumentException("Invalid bee slot list");
		}
		Set<Integer> indices = new HashSet<>();
		for (int i = 0; i < list.size(); i++) {
			CompoundTag entry = list.getCompound(i);
			if (!entry.contains("entity_data", Tag.TAG_COMPOUND) || entry.getCompound("entity_data").isEmpty()
					|| entry.contains("slot_index") && !entry.contains("slot_index", Tag.TAG_INT)) {
				throw new IllegalArgumentException("Invalid bee slot identity");
			}
			int index = entry.contains("slot_index") ? entry.getInt("slot_index") : i;
			if (index < 0 || index >= capacity || !indices.add(index)) {
				throw new IllegalArgumentException("Duplicate or out-of-range bee slot");
			}
			for (String key : Set.of("ticks_in_hive", "min_occupation_ticks", "base_min_occupation_ticks")) {
				if (entry.contains(key) && (!entry.contains(key, Tag.TAG_INT) || entry.getInt(key) < 0)) {
					throw new IllegalArgumentException("Invalid bee progress");
				}
			}
			if (entry.contains("has_nectar") && !entry.contains("has_nectar", Tag.TAG_BYTE)
					|| entry.contains("progress") && (!entry.contains("progress", Tag.TAG_FLOAT)
							|| !Float.isFinite(entry.getFloat("progress")))) {
				throw new IllegalArgumentException("Invalid bee state");
			}
			if (entry.contains("state")) {
				if (!entry.contains("state", Tag.TAG_STRING)) throw new IllegalArgumentException("Invalid bee state");
				BeeState.valueOf(entry.getString("state"));
			}
		}
		return list;
	}

	// ===== 网络同步框架 =====

	/**
	 * 添加容器追踪器 — 同步蜜蜂状态到客户端
	 * <br/>
	 * 每只蜜蜂同步：
	 * <ul>
	 *   <li>state（枚举 ordinal）— 状态灯渲染</li>
	 *   <li>progress（float）— 进度条渲染</li>
	 *   <li>hasNectar（boolean）— 状态灯渲染</li>
	 *   <li>beeData（ItemStack 标签）— 蜜蜂完整 NBT，供客户端渲染蜜蜂实体、名称、tooltip</li>
	 *   <li>ticksInHive（int）— tooltip 进度显示</li>
	 *   <li>minOccupationTicks（int）— tooltip 进度显示</li>
	 * </ul>
	 * <p>
	 * Mekanism 10.4 使用 SyncableItemStack 传输标签。只有蜂槽变化时才复制完整 NBT。
	 *
	 * @param container 待注册追踪器的容器
	 */
	void addContainerTrackers(MekanismContainer container) {
		BeeSlot[] beeSlots = manager.getBeeSlots();
		int beeSlotCount = manager.getBeeSlotCount();
		for (int i = 0; i < beeSlotCount; i++) {
			final BeeSlot slot = beeSlots[i];
			BeeProgressSyncState progressSync = new BeeProgressSyncState(slot,
					() -> manager.getLevel() == null ? 0L : manager.getLevel().getGameTime());
			// 状态枚举 — 通过 ordinal 同步
			container.track(SyncableEnum.create(
					ApiarySlotSerializer::stateByOrdinal,
					BeeState.IDLE,
					slot::getState,
					slot::setState
			));
			// 生产进度 — 供 GUI 进度条渲染
			container.track(SyncableFloat.create(
					progressSync::progress,
					slot::setProgress
			));
			// 是否有蜜 — 供 GUI 状态灯渲染
			container.track(SyncableBoolean.create(
					slot::hasNectar,
					slot::setHasNectar
			));
			container.track(beeDataTracker(slot));
			// 已居住 tick 数 — tooltip 进度显示
			container.track(SyncableInt.create(
					progressSync::ticks,
					slot::setTicksInHive
			));
			// 最小 occupation ticks — tooltip 进度显示
			container.track(SyncableInt.create(
					slot::getMinOccupationTicks,
					slot::setMinOccupationTicks
			));
		}
	}

	/**
	 * 载体沿用现有的纸物品格式，空槽位也要发送无标签的纸，以便清空客户端上次查看的蜜蜂。
	 * 普通变更由 setBeeData 替换引用，重载时的蜂种迁移则只替换原标签中的 type。
	 */
	static SyncableItemStack beeDataTracker(BeeSlot slot) {
		return SyncableItemStack.create(new Supplier<>() {
			private CompoundTag source;
			private Tag sourceType;
			private ItemStack snapshot;

			@Override
			public ItemStack get() {
				CompoundTag data = slot.getBeeData();
				Tag type = data == null ? null : data.get("type");
				if (snapshot == null || source != data || sourceType != type) {
					ItemStack next = new ItemStack(Items.PAPER);
					if (data != null) next.setTag(data.copy());
					snapshot = next;
					source = data;
					sourceType = type;
				}
				return snapshot;
			}
		}, stack -> slot.setBeeData(stack.getTag() == null ? null : stack.getTag().copy()));
	}

	/**
	 * 通过 ordinal 查找 BeeState（带边界保护）
	 *
	 * @param ordinal 枚举序号
	 * @return 对应的 BeeState，越界返回 IDLE
	 */
	private static BeeState stateByOrdinal(int ordinal) {
		BeeState[] values = BeeState.values();
		return ordinal >= 0 && ordinal < values.length ? values[ordinal] : BeeState.IDLE;
	}
}
