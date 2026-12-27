package com.ayoshiko.productivebeesgenesis.mixin;

import com.ayoshiko.productivebeesgenesis.CollectValidUpgradesEventHandler;
import com.ayoshiko.productivebeesgenesis.apiary.IPbUpgradeProvider;
import com.ayoshiko.productivebeesgenesis.apiary.PbUpgradeInventorySlot;
import com.ayoshiko.productivebeesgenesis.apiary.PbUpgradeType;
import cy.jdkdigital.productivelib.common.block.entity.UpgradeableBlockEntity;
import cy.jdkdigital.productivelib.common.item.AbstractUpgradeItem;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 在本模组机器上批量安装支持的 PB 升级，并保护被拒绝的物品。 */
@Mixin(value = AbstractUpgradeItem.class, remap = false)
public abstract class AbstractUpgradeItemMixin {

	@Inject(method = "useOn", at = @At("HEAD"), cancellable = true, remap = true)
	private void productivebeesgenesis$installPbUpgradeBulk(
			UseOnContext context, CallbackInfoReturnable<InteractionResult> cir) {
		// 1. 玩家与潜行检查 — PB 原版 useOn 也会检查，但提前返回避免无谓查方块实体
		Player player = context.getPlayer();
		if (player == null || !player.isShiftKeyDown()) return;

		// 2. 服务端检查 — 安装操作只在服务端执行
		Level level = context.getLevel();
		if (level == null || level.isClientSide) return;

		// 3. 手持物品非空检查
		ItemStack stack = context.getItemInHand();
		if (stack.isEmpty()) return;

		BlockEntity blockEntity = level.getBlockEntity(context.getClickedPos());
		int added;
		if (blockEntity instanceof IPbUpgradeProvider provider) {
			PbUpgradeType type = PbUpgradeInventorySlot.getUpgradeType(stack);
			added = type == null ? 0 : provider.installPbUpgradeBulk(type, stack.getCount());
		} else if (blockEntity instanceof UpgradeableBlockEntity machine) {
			Boolean valid = CollectValidUpgradesEventHandler.nativeUpgradeValidity(blockEntity, stack);
			if (valid == null) return;
			added = valid ? CollectValidUpgradesEventHandler.installNative(machine, stack) : 0;
		} else return;
		if (added <= 0) {
			// 已达上限或无法安装 — 必须取消原 useOn，防止 PB 上游 bug 无条件消耗物品
			// PB 原版 useOn 调用 insertItem(false) 后无视返回值，无条件设置 hasInsertedUpgrade=true 并 shrink(1)
			// 此处返回 PASS 不消耗物品、不挥手，规避物品丢失
			cir.setReturnValue(InteractionResult.PASS);
			return;
		}

		// 7. 消耗物品 — 非创造模式按实际安装数缩减手持堆叠
		if (!player.isCreative()) {
			stack.shrink(added);
		}

		// 8. 挥手动画 — 与 PB 原版 useOn 行为一致，反馈玩家安装成功
		player.swing(context.getHand());

		// 9. 返回 SUCCESS 并取消原 useOn — 跳过 PB 原版的 setCount(1) + insertItem 逻辑
		cir.setReturnValue(InteractionResult.SUCCESS);
	}
}
