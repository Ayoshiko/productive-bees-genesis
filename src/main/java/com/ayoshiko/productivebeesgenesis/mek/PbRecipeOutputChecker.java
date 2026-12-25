package com.ayoshiko.productivebeesgenesis.mek;

import com.ayoshiko.productivebeesgenesis.util.DevLog;
import com.ayoshiko.productivebeesgenesis.util.UselessByproductUpgradeHelper;
import cy.jdkdigital.productivebees.common.recipe.CentrifugeRecipe;
import cy.jdkdigital.productivelib.common.recipe.TagOutputRecipe.ChancedOutput;
import mekanism.api.inventory.IInventorySlot;
import mekanism.common.util.InventoryUtils;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
	 * PB 配方输出检查器 — 封装配方输出兼容性、流体输出存在性、输出受阻判定等纯检查逻辑
	 * <br/>
	 * 从 {@link PbRecipeProcessor} 抽取，遵循单一职责原则：只负责配方输出的只读检查，
	 * 不涉及状态变更、进度推进或能量扣除。所有方法均为静态，无实例状态。
	 * <p>
	 * 线程安全：所有方法均为无状态纯函数，依赖传入参数，线程安全由调用方保证。
	 *
	 * @since 2.0.0
	 * @see PbRecipeProcessor
	 */
final class PbRecipeOutputChecker {

	/** 工具类，禁止实例化 */
	private PbRecipeOutputChecker() {
	}

	/**
	 * 检查PB配方输出与现有输出槽内容是否兼容
	 * <br/>
	 * 判定标准：<b>至少一种产物能落进某个输出槽</b>（槽位为空或可与之堆叠）。
	 * PB 输出写入器会把产物路由到任意可用槽位，不按配方 Map 顺序绑定固定槽。
	 *
	 * @param recipe				PB离心配方
	 * @param outputSlot			主输出槽
	 * @param secondaryOutputSlot	副输出槽1（可为null）
	 * @return true 如果配方输出与现有槽内容兼容
	 */
	public static boolean isPbOutputCompatible(CentrifugeRecipe recipe,
			@NotNull IInventorySlot outputSlot,
			@Nullable IInventorySlot secondaryOutputSlot) {
		return isPbOutputCompatible(recipe, outputSlot, secondaryOutputSlot, null);
	}

	/** 检查主、副1、副2三个物品输出槽是否能接收此 PB 配方。 */
	public static boolean isPbOutputCompatible(CentrifugeRecipe recipe,
			@NotNull IInventorySlot outputSlot,
			@Nullable IInventorySlot secondaryOutputSlot,
			@Nullable IInventorySlot tertiaryOutputSlot) {
		return isPbOutputCompatible(recipe, outputSlot, secondaryOutputSlot, tertiaryOutputSlot, false);
	}

	/**
	 * 检查输出槽兼容性，并可忽略已由副产物销毁升级过滤的蜜蜡。
	 * <br/>
	 * <b>为什么是「任一产物可放」而不是「全部产物一对一完全匹配」：</b>
	 * 产物种类可能多于三个物理输出槽（如屠夫蜜脾的 4 种肉，安装 7 个稳定性升级后概率产物
	 * 100% 触发；多模组整合包中种类更多）。完全匹配判定对这类配方永远返回 false，
	 * 会让工厂输入槽直接拒收（AE2/SFM 都送不进去）。放不下的种类由
	 * {@link PbRecipeFlusher} 延迟提交后续排空，机器只要能写出一种产物就能推进。
	 */
	public static boolean isPbOutputCompatible(CentrifugeRecipe recipe,
			@NotNull IInventorySlot outputSlot,
			@Nullable IInventorySlot secondaryOutputSlot,
			@Nullable IInventorySlot tertiaryOutputSlot,
			boolean discardWax) {
		Map<ItemStack, ChancedOutput> outputs = PbRecipeCompleter.getRecipeOutputsCached(recipe);
		if (outputs.isEmpty()) {
			return true;
		}
		boolean hasCandidate = false;
		for (Map.Entry<ItemStack, ChancedOutput> entry : outputs.entrySet()) {
			ChancedOutput chanced = entry.getValue();
			if (chanced == null || chanced.chance() <= 0.0f || Math.max(0, chanced.max()) <= 0) continue;
			if (discardWax && UselessByproductUpgradeHelper.isWax(entry.getKey())) continue;
			hasCandidate = true;
			ItemStack template = entry.getKey();
			if (canPlace(template, outputSlot)
					|| canPlace(template, secondaryOutputSlot)
					|| canPlace(template, tertiaryOutputSlot)) {
				return true;
			}
		}
		// 全部产物都被过滤（如仅蜜蜡且已装副产物销毁升级）时不阻塞输入
		return !hasCandidate;
	}

	/** 槽位为空或可与模板堆叠时视为可放置（不判满：数量不足由 flusher 按批量回退处理）。 */
	private static boolean canPlace(ItemStack template, @Nullable IInventorySlot slot) {
		if (slot == null) return false;
		ItemStack existing = slot.getStack();
		return existing.isEmpty() || InventoryUtils.areItemsStackable(template, existing);
	}

	/** 检查配方是否有实际物品输出，已安装升级时蜜蜡输出不计入阻塞判定。 */
	public static boolean hasItemOutput(PbRecipeContext context, CentrifugeRecipe recipe) {
		for (Map.Entry<ItemStack, ChancedOutput> entry : PbRecipeCompleter.getRecipeOutputsCached(recipe).entrySet()) {
			ChancedOutput chanced = entry.getValue();
			if (chanced == null || chanced.chance() <= 0.0f || Math.max(0, chanced.max()) <= 0) continue;
			if (context.suppressesUselessByproducts()
					&& UselessByproductUpgradeHelper.isWax(entry.getKey())) continue;
			return true;
		}
		return false;
	}

	/** 只有本次推进会跨过当前批次时，才需要检查能否继续下一批。 */
	static boolean isOutputBlocked(PbRecipeContext context, int process, CentrifugeRecipe recipe,
			boolean isFluidTankFull) {
		// 直输 AE 先尝试交付，拒收的余量由已付缓冲保管。
		if (context.productivebeesgenesis$isDirectAeOutputEnabled()) return false;
		if (context.productivebeesgenesis$outputSlotsFull(process) && hasItemOutput(context, recipe)) {
			return true;
		}
		if (recipe instanceof PbCentrifugeRecipeSnapshot.FrozenRecipe frozen) {
			return frozen.isFluidOutputBlocked(context, isFluidTankFull);
		}
		return isFluidOutputBlocked(context, recipe.getFluidOutputs(), isFluidTankFull);
	}

	/** 仅读取模板。检查异常交由车道处理入口记录，不能按无流体继续扣费。 */
	static boolean isFluidOutputBlocked(PbRecipeContext context, FluidStack fluid, boolean isFluidTankFull) {
		if (fluid.isEmpty() || context.suppressesUselessByproducts() && UselessByproductUpgradeHelper.isHoney(fluid)) {
			return false;
		}
		if (isFluidTankFull) return true;
		boolean mismatch = context.isFluidTankTypeMismatch(fluid);
		if (mismatch) {
			DevLog.warn("fluid_tank", "流体类型不匹配,触发暂停");
		}
		return mismatch;
	}
}
