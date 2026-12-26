package com.ayoshiko.productivebeesgenesis.apiary;

import com.ayoshiko.productivebeesgenesis.port.CustomData;
import com.ayoshiko.productivebeesgenesis.port.DataComponents;
import cy.jdkdigital.productivebees.common.entity.bee.ConfigurableBee;
import cy.jdkdigital.productivebees.common.entity.bee.ProductiveBee;
import cy.jdkdigital.productivebees.common.item.BeeCage;
import cy.jdkdigital.productivebees.init.ModItems;
import cy.jdkdigital.productivebees.setup.BeeReloadListener;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Bee;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
	 * 蜂笼操作处理器
	 * <br/>
	 * 从 {@link ApiarySlotManager} 拆分，专门负责蜂笼与蜜蜂槽之间的双向转移逻辑：
	 * <ul>
	 *   <li>tick 驱动的自动装入/取出（{@link #processCageInput}）</li>
	 *   <li>玩家右键触发的蜂笼/刷怪蛋操作（{@link #tryCageBeeAtSlot} / {@link #tryReleaseBeeAtSlot}）</li>
	 * </ul>
	 * <p>
	 * 通过组合关系持有 {@link ApiarySlotManager} 引用，访问槽位数据与方块实体回调。
	 * 蜜蜂与库存数据仍由 ApiarySlotManager 管理；本类只保管各操作的首个日志根因。
	 * <p>
	 * 线程安全：与 ApiarySlotManager 相同，服务端单线程执行；
	 * BeeSlot 内部 synchronized 保证客户端同步线程与服务端 tick 线程并发读写安全。
	 */
class ApiaryCageHandler {

	private ApiaryFailureLog inputFailure;
	private ApiaryFailureLog spawnEggFailure;
	private ApiaryFailureLog normalizationFailure;

	/** 所属槽位管理器 — 访问蜜蜂槽、蜂笼槽、方块实体回调 */
	private final ApiarySlotManager manager;

	/**
	 * 构造蜂笼操作处理器
	 *
	 * @param manager 所属槽位管理器
	 */
	ApiaryCageHandler(ApiarySlotManager manager) {
		this.manager = manager;
	}

	// ===== tick 驱动的蜂笼 I/O =====

	/**
	 * 处理蜂笼输入 — 双向转移蜜蜂，或批量消费资源蜂刷怪蛋
	 * <br/>
	 * 每次服务端 tick 由 {@link ApiaryTickHandler} 调用。支持三种操作：
	 * <ol>
	 *   <li>装入蜜蜂：cageInSlot 有含蜜蜂的蜂笼 → 蜜蜂转移到空 BeeSlot → 空蜂笼输出到 cageOutSlot</li>
	 *   <li>取出蜜蜂：cageInSlot 有空蜂笼 + 存在非空 BeeSlot → 蜜蜂从 BeeSlot 转移到蜂笼 → 含蜜蜂的蜂笼输出到 cageOutSlot</li>
	 *   <li>批量装入：cageInSlot 有资源蜂刷怪蛋 → 按空槽数量直接写入 BeeSlot</li>
	 * </ol>
	 * <p>
	 * 先区分含蜂蜂笼与空蜂笼；满箱时仍允许空蜂笼取出蜜蜂。
	 * <p>
	 * 异常捕获：单只蜂笼处理失败不影响整体运行，记录错误日志。
	 */
	void processCageInput() {
		if (manager.hasInvalidBeeData()) return;
		var cageInSlot = manager.getCageInSlot();
		if (cageInSlot.isEmpty()) return;

		ItemStack cageStack = cageInSlot.getStack();
		if (cageStack.isEmpty()) return;

		try {
			if (isCageItem(cageStack)) {
				if (isFilledCage(cageStack)) {
					if (tryInsertBeeFromCage(cageStack)) {
						ApiaryFailureLog.recovered(manager.getTile().getBlockPos(), inputFailure);
						inputFailure = null;
					}
				} else {
					if (tryExtractBeeToCage(cageStack)) {
						ApiaryFailureLog.recovered(manager.getTile().getBlockPos(), inputFailure);
						inputFailure = null;
					}
				}
				return;
			}
			// 满箱无需解析蛋组件、查询蜂种或构造临时蜜蜂；空槽出现后本刻立即恢复。
			if (countEmptyBeeSlots(manager.getBeeSlots()) == 0) return;
			// 刷怪蛋不走蜂笼输出逻辑，按空槽数量批量直接写入蜜蜂数据。
			BeeSpawnEggHelper.BeeSpawnEggData spawnEgg = BeeSpawnEggHelper.resolve(cageStack);
			if (spawnEgg != null) {
				tryInsertBeesFromSpawnEggInput(cageStack, spawnEgg);
				return;
			}
		} catch (Exception e) {
			inputFailure = ApiaryFailureLog.record(manager.getTile().getBlockPos(), inputFailure,
					manager, "cage-input", -1, e);
		}
	}

	/**
	 * 将输入槽中的一叠资源蜂刷怪蛋批量分配到空蜜蜂槽。
	 * <br/>
	 * 只解析一次刷怪蛋类型，并按选中槽位优先、其余槽位顺序填充，避免每个槽位重复读取组件。
	 * 输入槽仅按实际写入数量扣除，蜂箱已满时保留剩余刷怪蛋。
	 */
	private void tryInsertBeesFromSpawnEggInput(
			ItemStack eggStack, BeeSpawnEggHelper.BeeSpawnEggData spawnEgg) {
		BeeSlot[] beeSlots = manager.getBeeSlots();
		int toInsert = Math.min(eggStack.getCount(), countEmptyBeeSlots(beeSlots));
		if (toInsert <= 0) return;
		if (!isKnownConfigurableBee(spawnEgg)) return;
		CompoundTag beeData = buildBeeDataFromSpawnEgg(spawnEgg);
		if (beeData == null) return;

		int inserted = 0;
		int selected = manager.getTile().getSelectedBeeSlot();
		if (selected >= 0 && selected < beeSlots.length && beeSlots[selected].isEmpty()) {
			populateBeeSlotFromData(beeSlots[selected], beeData);
			inserted++;
		}
		for (int index = 0; index < beeSlots.length && inserted < toInsert; index++) {
			if (index == selected || !beeSlots[index].isEmpty()) continue;
			populateBeeSlotFromData(beeSlots[index], beeData);
			inserted++;
		}

		if (inserted > 0) {
			manager.getCageInSlot().shrinkStack(inserted, Action.EXECUTE);
			manager.getTile().setChanged();
			ApiaryFailureLog.recovered(manager.getTile().getBlockPos(), inputFailure);
			inputFailure = null;
		}
	}

	private static int countEmptyBeeSlots(BeeSlot[] beeSlots) {
		int empty = 0;
		for (BeeSlot slot : beeSlots) {
			if (slot.isEmpty()) empty++;
		}
		return empty;
	}

	/**
	 * 尝试从蜂笼装入蜜蜂到空 BeeSlot
	 * <br/>
	 * 流程：读取蜂笼 CUSTOM_DATA → 查找空 BeeSlot → 转移蜜蜂数据 → 空蜂笼输出到 cageOutSlot
	 *
	 * @param cageStack 蜂笼物品栈
	 * @return true 如果成功装入蜜蜂
	 */
	private boolean tryInsertBeeFromCage(ItemStack cageStack) {
		// PB蜂笼使用 CUSTOM_DATA 组件存储蜜蜂数据（key="entity"），非 ENTITY_DATA
		var customData = com.ayoshiko.productivebeesgenesis.port.ForgeComponents.get(cageStack, DataComponents.CUSTOM_DATA);
		if (customData == null) return false;
		if (!customData.contains("entity")) return false;

		BeeSlot[] beeSlots = manager.getBeeSlots();
		// Bug 4：优先放入选中的空槽位，未选择时按顺序查找第一个空槽位（与 tryExtractBeeToCage 对称设计）
		BeeSlot emptySlot = null;
		int selected = manager.getTile().getSelectedBeeSlot();
		if (selected >= 0 && selected < beeSlots.length) {
			BeeSlot selectedSlot = beeSlots[selected];
			if (selectedSlot.isEmpty()) {
				emptySlot = selectedSlot;
			}
		}
		if (emptySlot == null) {
			for (BeeSlot slot : beeSlots) {
				if (slot.isEmpty()) {
					emptySlot = slot;
					break;
				}
			}
		}
		if (emptySlot == null) return false;

		// 模块 4 修复：区分普通蜂笼和加固蜂笼
		// PB 原版 BeeCage.postItemUse（普通蜂笼）：shrink(1) 不返还空蜂笼（一次性消耗）
		// PB 原版 SturdyBeeCage.postItemUse（加固蜂笼）：shrink(1) + 给玩家一个新空蜂笼（可反复使用）
		boolean isSturdyCage = cageStack.is(ModItems.STURDY_BEE_CAGE.get());
		ItemStack emptyCage = ItemStack.EMPTY;
		if (isSturdyCage) {
			var outputSlot = manager.getCageOutSlot();
			ItemStack output = outputSlot.getStack();
			if (!output.isEmpty() && (output.getItem() != cageStack.getItem()
					|| output.getCount() >= outputSlot.getLimit(output))) return false;
			emptyCage = cageStack.copyWithCount(1);
			com.ayoshiko.productivebeesgenesis.port.ForgeComponents.remove(emptyCage,DataComponents.CUSTOM_DATA);
			if (!outputSlot.insertItem(emptyCage, Action.SIMULATE, AutomationType.INTERNAL).isEmpty()) return false;
		}
		populateBeeSlotFromData(emptySlot, customData.copyTag());
		if (!emptyCage.isEmpty() && !manager.getCageOutSlot()
				.insertItem(emptyCage, Action.EXECUTE, AutomationType.INTERNAL).isEmpty()) {
			emptySlot.clear();
			return false;
		}

		// 转移成功：从输入槽移除一个蜂笼（普通/加固蜂笼都消耗）
		manager.getCageInSlot().shrinkStack(1, Action.EXECUTE);
		// 标记方块实体需要保存
		manager.getTile().setChanged();
		return true;
	}

	/**
	 * 尝试从 BeeSlot 取出蜜蜂到空蜂笼
	 * <br/>
	 * 流程：查找第一个非空 BeeSlot → 将 beeData 写入蜂笼 CUSTOM_DATA → 清空 BeeSlot → 含蜜蜂的蜂笼输出到 cageOutSlot
	 *
	 * @param cageStack 空蜂笼物品栈
	 * @return true 如果成功取出蜜蜂
	 */
	private boolean tryExtractBeeToCage(ItemStack cageStack) {
		// 蜂笼必须为空（无 CUSTOM_DATA 或 CUSTOM_DATA 无 "entity" 字段）
		var existingData = com.ayoshiko.productivebeesgenesis.port.ForgeComponents.get(cageStack, DataComponents.CUSTOM_DATA);
		if (existingData != null && existingData.contains("entity")) return false;
		var outputSlot = manager.getCageOutSlot();
		ItemStack output = outputSlot.getStack();
		if (!output.isEmpty() && (output.getItem() != cageStack.getItem()
				|| output.getCount() >= outputSlot.getLimit(output))) return false;

		BeeSlot[] beeSlots = manager.getBeeSlots();
		// Bug 9：优先取出选中的蜜蜂槽位，未选择时按顺序查找第一个非空槽位
		BeeSlot occupiedSlot = null;
		int selected = manager.getTile().getSelectedBeeSlot();
		if (selected >= 0 && selected < beeSlots.length) {
			BeeSlot selectedSlot = beeSlots[selected];
			if (!selectedSlot.isEmpty()) {
				occupiedSlot = selectedSlot;
			}
		}
		if (occupiedSlot == null) {
			for (BeeSlot slot : beeSlots) {
				if (!slot.isEmpty()) {
					occupiedSlot = slot;
					break;
				}
			}
		}
		if (occupiedSlot == null) return false;

		// 创建含蜜蜂的蜂笼：将 beeData 写入 CUSTOM_DATA
		CompoundTag beeData = normalizeBeeData(occupiedSlot.getBeeData());
		if (beeData == null) return false;

		ItemStack filledCage = cageStack.copy();
		filledCage.setCount(1);
		// 防御性 copy，避免共享 BeeSlot 内部引用（与 tryInsertBeeFromCage 一致）
		com.ayoshiko.productivebeesgenesis.port.ForgeComponents.set(filledCage, DataComponents.CUSTOM_DATA, CustomData.of(beeData));

		// 尝试将含蜜蜂的蜂笼插入输出槽
		ItemStack remainder = manager.getCageOutSlot().insertItem(filledCage, Action.EXECUTE, AutomationType.INTERNAL);
		if (!remainder.isEmpty()) {
			// 输出槽已满，无法放入含蜜蜂的蜂笼
			return false;
		}

		// 取出成功：清空 BeeSlot，从输入槽移除一个空蜂笼
		occupiedSlot.clear();
		manager.getCageInSlot().shrinkStack(1, Action.EXECUTE);
		// 标记方块实体需要保存
		manager.getTile().setChanged();
		return true;
	}

	// ===== 桶式蜂笼操作（第三种并存机制） =====

	/**
	 * 桶式操作：从指定槽位取出蜜蜂，生成装好的蜂笼
	 * <br/>
	 * 玩家右键点击蜜蜂格子，手持空蜂笼时触发。将选中格子的蜜蜂装入蜂笼，
	 * 返回装好的蜂笼（不修改 BeeSlot 和 cursorCage）。
	 * 调用方负责分配蜂笼去向，成功后调用 {@link #confirmCageExtraction} 清空 BeeSlot。
	 *
	 * @param slotIndex  目标蜜蜂槽位索引
	 * @param cursorCage 玩家手持的空蜂笼（不会被修改）
	 * @return 装好的蜂笼；失败返回 ItemStack.EMPTY
	 */
	ItemStack tryCageBeeAtSlot(int slotIndex, ItemStack cursorCage) {
		if (slotIndex < 0 || slotIndex >= manager.getBeeSlotCount()) return ItemStack.EMPTY;
		if (!isCageItem(cursorCage) || isFilledCage(cursorCage)) return ItemStack.EMPTY;

		BeeSlot targetSlot = manager.getBeeSlot(slotIndex);
		if (targetSlot.isEmpty()) return ItemStack.EMPTY;

		CompoundTag beeData = normalizeBeeData(targetSlot.getBeeData());
		if (beeData == null) return ItemStack.EMPTY;

		// 创建含蜜蜂的蜂笼：将 beeData 写入 CUSTOM_DATA（防御性 copy，避免共享 BeeSlot 内部引用）
		ItemStack filledCage = cursorCage.copyWithCount(1);
		com.ayoshiko.productivebeesgenesis.port.ForgeComponents.set(filledCage, DataComponents.CUSTOM_DATA, CustomData.of(beeData));
		return filledCage;
	}

	/**
	 * 确认蜜蜂取出成功 — 清空指定槽位的 BeeSlot 并标记保存
	 * <br/>
	 * 由调用方在成功分配蜂笼去向（光标/物品栏/cageOutSlot）后调用，
	 * 确保蜜蜂只在蜂笼有去处时才被移除。
	 *
	 * @param slotIndex 目标蜜蜂槽位索引
	 */
	void confirmCageExtraction(int slotIndex) {
		if (slotIndex < 0 || slotIndex >= manager.getBeeSlotCount()) return;
		manager.getBeeSlot(slotIndex).clear();
		manager.getTile().setChanged();
	}

	/**
	 * 桶式操作：从玩家手持的含蜜蜂蜂笼放入到指定空槽位
	 * <br/>
	 * 玩家右键点击空蜜蜂格子，手持含蜜蜂的蜂笼时触发。读取蜂笼 CUSTOM_DATA 中的
	 * entity 字段写入 BeeSlot，空蜂笼输出到 cageOutSlot，消耗手持蜂笼1个。
	 *
	 * @param slotIndex  目标蜜蜂槽位索引
	 * @param cursorCage 玩家手持的含蜜蜂蜂笼（将被 shrink 1）
	 * @return true 如果成功放入
	 */
	boolean tryReleaseBeeAtSlot(int slotIndex, ItemStack cursorCage) {
		if (manager.hasInvalidBeeData()) return false;
		if (slotIndex < 0 || slotIndex >= manager.getBeeSlotCount()) return false;
		if (!isCageItem(cursorCage) || !isFilledCage(cursorCage)) return false;

		BeeSlot targetSlot = manager.getBeeSlot(slotIndex);
		if (!targetSlot.isEmpty()) return false;

		// 读取蜂笼 CUSTOM_DATA 中的蜜蜂 entity 数据
		CustomData customData = com.ayoshiko.productivebeesgenesis.port.ForgeComponents.get(cursorCage, DataComponents.CUSTOM_DATA);
		if (customData == null) return false;
		CompoundTag beeData = customData.copyTag();
		if (beeData == null || !beeData.contains("entity")) return false;

		// 将蜜蜂数据填充到空槽位（防御性 copy + 重置运行时状态）
		populateBeeSlotFromData(targetSlot, beeData);

		// 模块 4 修复：区分普通蜂笼和加固蜂笼
		// 普通蜂笼：仅消耗（不返还空蜂笼，与 PB 原版 BeeCage.postItemUse 一致）
		// 加固蜂笼：返还空蜂笼到 cageOutSlot（与 PB 原版 SturdyBeeCage.postItemUse 一致）
		boolean isSturdyCage = cursorCage.is(ModItems.STURDY_BEE_CAGE.get());
		if (isSturdyCage) {
			// 加固蜂笼：创建空蜂笼并输出到 cageOutSlot
			ItemStack emptyCage = cursorCage.copyWithCount(1);
			com.ayoshiko.productivebeesgenesis.port.ForgeComponents.remove(emptyCage,DataComponents.CUSTOM_DATA);
			ItemStack remainder = manager.getCageOutSlot().insertItem(emptyCage, Action.EXECUTE, AutomationType.INTERNAL);
			if (!remainder.isEmpty()) {
				// 输出槽已满，回滚蜜蜂槽数据
				targetSlot.clear();
				return false;
			}
		}

		// 成功：消耗手持蜂笼1个（普通/加固蜂笼都消耗）
		cursorCage.shrink(1);
		manager.getTile().setChanged();
		return true;
	}

	// ===== 刷怪蛋直接放入（第四种机制，省去蜂笼捕捉步骤） =====

	/**
	 * 刷怪蛋放入：将资源蜜蜂刷怪蛋直接放入指定空槽位
	 * <br/>
	 * 玩家手持 PB 资源蜜蜂刷怪蛋右键点击空蜜蜂格子时触发。
	 * 从刷怪蛋 ENTITY_DATA 读取蜜蜂类型，构造与蜂笼捕获等价的 beeData 写入 BeeSlot。
	 * 与蜂笼路径的区别：无需 cageOutSlot 输出空容器，直接消耗刷怪蛋。
	 *
	 * @param slotIndex    目标蜜蜂槽位索引
	 * @param cursorEgg    玩家手持的刷怪蛋（生存模式消耗 1 个）
	 * @param player       执行操作的玩家（用于保留创造模式无限材料语义）
	 * @return true 如果成功放入
	 */
	boolean tryInsertBeeFromSpawnEgg(int slotIndex, ItemStack cursorEgg, Player player) {
		if (manager.hasInvalidBeeData()) return false;
		if (slotIndex < 0 || slotIndex >= manager.getBeeSlotCount()) return false;
		if (player == null) return false;
		BeeSlot targetSlot = manager.getBeeSlot(slotIndex);
		if (!targetSlot.isEmpty()) return false;

		BeeSpawnEggHelper.BeeSpawnEggData spawnEgg = BeeSpawnEggHelper.resolve(cursorEgg);
		if (spawnEgg == null || !isKnownConfigurableBee(spawnEgg)) return false;

		// 按刷怪蛋实体类型构造等价蜂笼 beeData；可配置蜂额外应用 ENTITY_DATA.type。
		CompoundTag beeData = buildBeeDataFromSpawnEgg(spawnEgg);
		if (beeData == null) return false;

		// 将蜜蜂数据填充到空槽位（防御性 copy + 重置运行时状态，与蜂笼路径一致）
		populateBeeSlotFromData(targetSlot, beeData);

		// 成功：消耗刷怪蛋1个（刷怪蛋为一次性消耗品，无容器返还）
		// 对齐原版刷怪蛋：生存模式消耗，创造模式保留无限材料。
		if (!player.getAbilities().instabuild) cursorEgg.shrink(1);
		manager.getTile().setChanged();
		return true;
	}

	/**
	 * 从 PB 刷怪蛋构建蜂笼等价的 beeData NBT。
	 * 可配置蜂从 ENTITY_DATA.type 恢复具体蜂种；石料、木材等专用蜂直接创建刷怪蛋绑定的实体类型。
	 *
	 * @param spawnEgg 已通过注册项与组件校验的 PB 蜜蜂蛋描述
	 * @return 等价蜂笼 beeData，解析失败返回 null
	 */
	private CompoundTag buildBeeDataFromSpawnEgg(BeeSpawnEggHelper.BeeSpawnEggData spawnEgg) {
		if (spawnEgg == null || manager.getLevel() == null || manager.getLevel().isClientSide) return null;
		try {
			Entity entity = spawnEgg.entityType().create(manager.getLevel());
			if (!(entity instanceof ProductiveBee bee)) return null;

			// 使用 PB 原版默认属性初始化，保证刷怪蛋直入与正常放出/捕获完全一致。
			if (bee instanceof ConfigurableBee configurable) {
				if (spawnEgg.configurableBeeType() == null) return null;
				configurable.setBeeType(spawnEgg.configurableBeeType().toString());
			}
			bee.setDefaultAttributes();
			bee.setHasNectar(false);

			// BeeCage.captureEntity 会写入 entity、type、完整实体 NBT、属性附件及 PB 标记，
			// 避免手工拼接遗漏字段导致客户端属性 Tooltip 为空。
			ItemStack cage = new ItemStack(ModItems.BEE_CAGE.get());
			BeeCage.captureEntity(bee, cage);
			CustomData customData = com.ayoshiko.productivebeesgenesis.port.ForgeComponents.get(cage, DataComponents.CUSTOM_DATA);
			if (customData == null) return null;
			CompoundTag result = customData.copyTag();
			ApiaryFailureLog.recovered(manager.getTile().getBlockPos(), spawnEggFailure);
			spawnEggFailure = null;
			return result;
		} catch (RuntimeException e) {
			spawnEggFailure = ApiaryFailureLog.record(manager.getTile().getBlockPos(), spawnEggFailure,
					manager, "spawn-egg-data", -1, e);
			return null;
		}
	}

	/** 专用实体蜂无需数据包定义；只有 configurable_bee 必须验证具体蜂种存在。 */
	private static boolean isKnownConfigurableBee(BeeSpawnEggHelper.BeeSpawnEggData spawnEgg) {
		ResourceLocation configurableType = spawnEgg.configurableBeeType();
		return configurableType == null || BeeReloadListener.INSTANCE.getData(configurableType.toString()) != null;
	}

	// ===== 槽位填充工具方法 =====

	/**
	 * 从蜂笼蜜蜂数据填充空槽位 — 防御性 copy 后写入槽位并重置运行时状态
	 * <br/>
	 * {@link #tryInsertBeeFromCage}（tick 自动装入）与 {@link #tryReleaseBeeAtSlot}（玩家桶式放入）
	 * 共用此逻辑，避免槽位初始化代码重复。
	 *
	 * @param slot    目标空槽位
	 * @param beeData 蜜蜂 NBT（来自蜂笼 CUSTOM_DATA，方法内部 copy 避免共享引用）
	 */
	private void populateBeeSlotFromData(BeeSlot slot, CompoundTag beeData) {
		CompoundTag copy = normalizeBeeData(beeData);
		slot.setBeeData(copy);
		slot.setTicksInHive(0);
		slot.setMinOccupationTicks(0);
		// 模块1修复：装入新蜜蜂时同步重置 base，触发 tick 处理器 fallback 到配置默认值
		slot.setBaseMinOccupationTicks(0);
		slot.setHasNectar(copy.getBoolean("HasNectar"));
		slot.setState(BeeState.IDLE);
		slot.setProgress(0.0f);
	}

	/**
	 * 为旧版或外部简化蜂笼数据补齐 PB 属性。
	 * 早期刷怪蛋直入逻辑只保存了 entity/type，旧存档或旧蜂笼仍可能携带这种数据。
	 * 已持有 PB 属性的蜜蜂直接保留原数据。
	 */
	private CompoundTag normalizeBeeData(CompoundTag source) {
		if (source == null) return null;
		CompoundTag copy = source.copy();
		BeeNbtHelper.restoreImportedGenes(copy);
		if (!copy.contains("type") || !BeeNbtHelper.geneName(copy, "productivity").isEmpty()) return copy;
		if (manager.getLevel() == null || manager.getLevel().isClientSide) return copy;
		try {
			EntityType<?> entityType = BeeNbtHelper.resolveEntityType(copy);
			if (entityType == null) return copy;
			Entity entity = entityType.create(manager.getLevel());
			if (!(entity instanceof Bee bee)) return copy;
			bee.load(copy);
			if (bee instanceof ConfigurableBee configurable) {
				configurable.setDefaultAttributes();
			}
			ItemStack cage = new ItemStack(ModItems.BEE_CAGE.get());
			BeeCage.captureEntity(bee, cage);
			CustomData customData = com.ayoshiko.productivebeesgenesis.port.ForgeComponents.get(cage, DataComponents.CUSTOM_DATA);
			if (customData == null) return copy;
			CompoundTag result = customData.copyTag();
			ApiaryFailureLog.recovered(manager.getTile().getBlockPos(), normalizationFailure);
			normalizationFailure = null;
			return result;
		} catch (RuntimeException e) {
			normalizationFailure = ApiaryFailureLog.record(manager.getTile().getBlockPos(), normalizationFailure,
					manager, "legacy-bee-data", -1, e);
			return copy;
		}
	}

	// ===== 蜂笼判定工具方法 =====

	/** 检查物品栈是否为蜂笼（普通蜂笼或坚固蜂笼） */
	private static boolean isCageItem(ItemStack stack) {
		return stack.is(ModItems.BEE_CAGE.get()) || stack.is(ModItems.STURDY_BEE_CAGE.get());
	}

	/** 检查蜂笼是否装有蜜蜂（CUSTOM_DATA 含 entity 字段） */
	private static boolean isFilledCage(ItemStack stack) {
		CustomData data = com.ayoshiko.productivebeesgenesis.port.ForgeComponents.get(stack, DataComponents.CUSTOM_DATA);
		return data != null && data.contains("entity");
	}
}
