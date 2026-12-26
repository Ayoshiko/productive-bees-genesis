package com.ayoshiko.productivebeesgenesis.apiary;

import com.ayoshiko.productivebeesgenesis.config.BalanceConfig;
import cy.jdkdigital.productivelib.common.block.entity.InventoryHandlerHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.NotNull;

import java.util.EnumMap;
import java.util.function.Function;

/**
	 * PB 升级安装桥接器 — 将 PB 原版潜行右键安装机制委托给自定义升级系统
	 * <br/>
	 * PB 原版 {@code AbstractUpgradeItem.useOn} 要求 {@code UpgradeableBlockEntity.getUpgradeHandler()}
	 * 返回 {@link InventoryHandlerHelper.UpgradeHandler} 实例，验证通过后调用 {@code insertItem} 安装。
	 * 本类继承 UpgradeHandler 使 instanceof 检查通过，重写 {@code insertItem} 拦截安装请求，
	 * 委托给自定义的安装回调（通常为 {@code tile.installPbUpgrade}），避免物品进入虚拟槽位
	 * （自定义系统使用 EnumMap 管理升级数量，不使用 PB 原版槽位）。
	 * <p>
	 * 设计原理：
	 * <ul>
	 *   <li>依赖倒置：通过 {@link Function} 回调解耦，不依赖具体的 handler 实现类</li>
	 *   <li>单一职责：仅负责桥接 PB 原版安装入口与自定义升级系统</li>
	 * </ul>
	 * <p>
	 * 线程安全：仅在主线程（玩家潜行右键交互）被调用，无并发。
	 */
public class PbUpgradeInstallHandler extends InventoryHandlerHelper.UpgradeHandler {

	/** 安装回调 — 接收升级类型，返回是否安装成功 */
	private final Function<PbUpgradeType, Boolean> installer;

	/**
	 * 构造 PB 升级安装桥接器
	 *
	 * @param tileEntity 所属方块实体（用于 CollectValidUpgradesEvent 触发）
	 * @param installer  安装回调（通常为 tile.installPbUpgrade 或 pbUpgradeHandler::installPbUpgrade）
	 */
	public PbUpgradeInstallHandler(BlockEntity tileEntity, Function<PbUpgradeType, Boolean> installer) {
		super(1, tileEntity);
		this.installer = installer;
	}

	@Override
	public int getSlots() {
		return 1;
	}

	@Override
	public int getSlotLimit(int slot) {
		return 1;
	}

	@Override
	public boolean isInputSlotItem(int slot, @NotNull ItemStack stack) {
		return slot == 0 && blockEntity instanceof IPbUpgradeProvider provider
				&& provider.isPbUpgradeSupported(PbUpgradeInventorySlot.getUpgradeType(stack));
	}

	@NotNull
	@Override
	public ItemStack getStackInSlot(int slot) {
		// 始终返回空，使 PB 认为槽位可用，触发 insertItem 调用
		return ItemStack.EMPTY;
	}

	@NotNull
	@Override
	public ItemStack insertItem(int slot, @NotNull ItemStack stack, boolean simulate, boolean external) {
		if (slot != 0 || !(blockEntity instanceof IPbUpgradeProvider provider)
				|| blockEntity.getLevel() == null || blockEntity.getLevel().isClientSide) return stack;
		PbUpgradeType type = PbUpgradeInventorySlot.getUpgradeType(stack);
		if (!provider.isPbUpgradeSupported(type)) return stack;
		if (simulate) {
			if (provider.getPbUpgradeInstalledCount(type) >= provider.getPbUpgradeLimit(type)) return stack;
			var counts = new EnumMap<PbUpgradeType, Integer>(PbUpgradeType.class);
			for (var upgrade : PbUpgradeType.values()) {
				int count = provider.getPbUpgradeInstalledCount(upgrade);
				if (count > 0) counts.put(upgrade, count);
			}
			if (!BalanceConfig.canInstall(type, counts)) return stack;
		} else if (!installer.apply(type)) {
			return stack;
		}
		// ProductiveLib 的三参数入口也委托至此。单次回调只安装一件，剩余物品仍归调用者。
		return stack.getCount() == 1 ? ItemStack.EMPTY : stack.copyWithCount(stack.getCount() - 1);
	}
}
