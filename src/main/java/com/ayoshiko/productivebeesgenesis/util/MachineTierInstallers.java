package com.ayoshiko.productivebeesgenesis.util;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.ayoshiko.productivebeesgenesis.apiary.MekApiaryBlock;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeBlock;
import com.ayoshiko.productivebeesgenesis.mek.MekCompatHooks;
import mekanism.api.tier.BaseTier;
import mekanism.common.block.attribute.Attribute;
import mekanism.common.block.attribute.AttributeUpgradeable;
import mekanism.common.item.ItemTierInstaller;
import mekanism.common.tier.FactoryTier;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod.EventBusSubscriber;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;

/** 单级安装器由方块放行；跨级安装器还须在潜行跳过方块交互前核对目标。 */
@EventBusSubscriber(modid = ProductiveBeesGenesis.MOD_ID)
public final class MachineTierInstallers {
	private MachineTierInstallers() {}

	public static boolean isSingleTierInstaller(ItemStack stack) {
		return stack.getItem() instanceof ItemTierInstaller
				|| (MekCompatHooks.isMekanismExtrasLoaded() && Extras.matches(stack))
				|| (MekCompatHooks.isEvolvedMekanismExtrasLoaded() && EvolvedExtras.matches(stack));
	}

	@SubscribeEvent(priority = EventPriority.LOWEST)
	public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
		if (!isMaxInstaller(event.getItemStack()) || event.getUseItem() == Event.Result.DENY || event.getEntity().isSpectator()) return;
		var level = event.getLevel();
		var state = level.getBlockState(event.getPos());
		if (!isMachine(state)) return;
		// 不强制允许物品使用，权限、冷却和消耗仍走原生入口。
		event.setUseBlock(Event.Result.DENY);
		if (level.isClientSide || Evolved.canReachLimit(state)) return;
		event.setCanceled(true);
		event.setCancellationResult(InteractionResult.FAIL);
		event.getEntity().displayClientMessage(Component.translatable(
				"message.productivebeesgenesis.max_installer_blocked"), true);
	}

	public static boolean isMaxInstaller(ItemStack stack) {
		return MekCompatHooks.isEvolvedMekanismLoaded() && Evolved.isMaxInstaller(stack);
	}

	public static boolean isConfiguredMaximum(BlockState state) {
		return isMachine(state) && Attribute.getBaseTier(state.getBlock()) == Evolved.limit();
	}

	private static boolean isMachine(BlockState state) {
		return state.getBlock() instanceof MekApiaryBlock<?, ?> || state.getBlock() instanceof MekCentrifugeBlock<?, ?>;
	}

	private static final class Evolved {
		static boolean isMaxInstaller(ItemStack stack) {
			return stack.getItem() instanceof fr.iglee42.evolvedmekanism.items.ItemMaxTierInstaller;
		}

		static BaseTier limit() {
			return fr.iglee42.evolvedmekanism.config.EMConfig.general.maxInstallerTier.getOrDefault();
		}

		static boolean canReachLimit(BlockState state) {
			var limit = limit();
			BaseTier tier = Attribute.getBaseTier(state.getBlock());
			if (tier == limit) return false;
			int tiers = FactoryTier.values().length;
			for (int step = 0; step < tiers; step++) {
				var upgrade = Attribute.get(state, AttributeUpgradeable.class);
				if (upgrade == null) return false;
				state = upgrade.upgradeResult(state, tier == null ? BaseTier.BASIC : tier);
				tier = Attribute.getBaseTier(state.getBlock());
				if (tier == limit) return true;
			}
			return false;
		}
	}

	private static final class Extras {
		static boolean matches(ItemStack stack) {
			return stack.getItem() instanceof com.jerry.mekanism_extras.common.item.ExtraItemTierInstaller;
		}
	}

	private static final class EvolvedExtras {
		static boolean matches(ItemStack stack) {
			return stack.getItem() instanceof io.github.masyumero.emextras.common.item.EMExtraItemTierInstaller;
		}
	}
}
