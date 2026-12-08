package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.apiary.ApiaryUpgradeData;
import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import mekanism.common.tile.interfaces.IRedstoneControl.RedstoneControl;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/** Runs the real Mekanism apiary tier-upgrade path in the isolated Forge server smoke. */
public final class ApiaryUpgradePortSmoke {

	private ApiaryUpgradePortSmoke() {
	}

	public static void verifyRedstoneStateSurvivesUpgrade(
			MinecraftServer server, ServerLevel level, BlockPos position) {
		if (!(level.getBlockEntity(position) instanceof TileEntityMekApiary source)) {
			throw new AssertionError("Expected the source apiary before the upgrade");
		}

		source.setControlType(RedstoneControl.HIGH);
		if (source.isPowered()) {
			throw new AssertionError("The test source apiary must start unpowered");
		}

		ApiaryUpgradeData upgradeData = source.getUpgradeData(server.registryAccess());
		if (upgradeData == null) {
			throw new AssertionError("The source apiary refused a valid tier upgrade");
		}
		if (upgradeData.redstone) {
			throw new AssertionError("The upgrade data changed an unpowered apiary to powered");
		}

		var targetBlock = ModBlocks.BASIC_MEK_APIARY_FACTORY.get();
		if (!level.setBlockAndUpdate(position, targetBlock.defaultBlockState())) {
			throw new AssertionError("The apiary factory block could not replace the source apiary");
		}
		if (!(level.getBlockEntity(position) instanceof TileEntityMekApiary target)) {
			throw new AssertionError("The replacement block did not create an apiary factory");
		}

		target.parseUpgradeData(server.registryAccess(), upgradeData);
		if (target.getControlType() != RedstoneControl.HIGH || target.isPowered()) {
			throw new AssertionError("The tier upgrade did not preserve HIGH mode with no redstone signal");
		}
	}
}
