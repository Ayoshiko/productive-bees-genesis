package com.ayoshiko.productivebeesgenesis.mixin.mek;

import com.ayoshiko.productivebeesgenesis.apiary.CentrifugeUpgradeDataHelper;
import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.mek.IMekCentrifugeTile;
import com.ayoshiko.productivebeesgenesis.resource.ResourceHiveHost;
import com.ayoshiko.productivebeesgenesis.util.MachineTierInstallers;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import mekanism.api.tier.BaseTier;
import mekanism.common.block.attribute.AttributeUpgradeable;
import mekanism.common.tile.interfaces.ITierUpgradable;
import mekanism.common.upgrade.IUpgradeData;
import net.minecraft.core.HolderLookup;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** 安装器取得升级数据前拒收；此时源槽、资源所有权及世界方块均未改变。 */
@Pseudo
@Mixin(targets = {
		"mekanism.common.item.ItemTierInstaller",
		"fr.iglee42.evolvedmekanism.items.ItemMaxTierInstaller",
		"com.jerry.mekextras.common.item.ItemExtraTierInstaller",
		"io.github.masyumero.emextras.common.item.EMExtraItemTierInstaller"
}, remap = false)
public abstract class ResourceUpgradeGuardMixin {
	// EM 1.2.1-fix3 首次升级后仍用原等级判断循环。候选已到上限时让原循环读取该等级并结束。
	// 单级安装器没有第二处 upgradeResult 调用。
	@WrapOperation(method = "useOn", at = @At(value = "INVOKE", ordinal = 1,
			target = "Lmekanism/common/block/attribute/AttributeUpgradeable;upgradeResult(Lnet/minecraft/world/level/block/state/BlockState;Lmekanism/api/tier/BaseTier;)Lnet/minecraft/world/level/block/state/BlockState;"),
			require = 0, expect = 0)
	private BlockState productivebeesgenesis$stopAtMaximum(AttributeUpgradeable upgrade, BlockState candidate,
			BaseTier tier, Operation<BlockState> original, @Local(argsOnly = true) UseOnContext context) {
		if (MachineTierInstallers.isMaxInstaller(context.getItemInHand())
				&& MachineTierInstallers.isConfiguredMaximum(candidate)) return candidate;
		return original.call(upgrade, candidate, tier);
	}

	@WrapOperation(method = "useOn", at = @At(value = "INVOKE",
			target = "Lmekanism/common/tile/interfaces/ITierUpgradable;getUpgradeData(Lnet/minecraft/core/HolderLookup$Provider;)Lmekanism/common/upgrade/IUpgradeData;"),
			require = 1)
	private IUpgradeData productivebeesgenesis$guardUpgrade(ITierUpgradable upgradable,
			HolderLookup.Provider provider, Operation<IUpgradeData> original,
			@Local(argsOnly = true) UseOnContext context, @Local(ordinal = 1) BlockState target) {
		if (upgradable instanceof BlockEntity source
				&& (source instanceof TileEntityMekApiary || source instanceof IMekCentrifugeTile)) {
			if (MachineTierInstallers.isMaxInstaller(context.getItemInHand())
					&& !MachineTierInstallers.isConfiguredMaximum(target)) return null;
			if (!ResourceHiveHost.canUpgrade(source) || !CentrifugeUpgradeDataHelper.canInstallTier(source, target)) return null;
		}
		return original.call(upgradable, provider);
	}
}
