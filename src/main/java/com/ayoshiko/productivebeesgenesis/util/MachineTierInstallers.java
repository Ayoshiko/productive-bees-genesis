package com.ayoshiko.productivebeesgenesis.util;

import com.ayoshiko.productivebeesgenesis.mek.MekCompatHooks;
import mekanism.common.item.ItemTierInstaller;
import net.minecraft.world.item.ItemStack;

/** 只把单次等级安装器的交互交回原物品，不把转换器、扳手或其它附属工具当成安装器。 */
public final class MachineTierInstallers {
	private MachineTierInstallers() {}

	public static boolean isSingleTierInstaller(ItemStack stack) {
		return stack.getItem() instanceof ItemTierInstaller
				|| (MekCompatHooks.isMekanismExtrasLoaded() && Extras.matches(stack))
				|| (MekCompatHooks.isEvolvedMekanismExtrasLoaded() && EvolvedExtras.matches(stack));
	}

	private static final class Extras {
		static boolean matches(ItemStack stack) {
			return stack.getItem() instanceof com.jerry.mekextras.common.item.ItemExtraTierInstaller;
		}
	}

	private static final class EvolvedExtras {
		static boolean matches(ItemStack stack) {
			return stack.getItem() instanceof io.github.masyumero.emextras.common.item.EMExtraItemTierInstaller;
		}
	}
}
