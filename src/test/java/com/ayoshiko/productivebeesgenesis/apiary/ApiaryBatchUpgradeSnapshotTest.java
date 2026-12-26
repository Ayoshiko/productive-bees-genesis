package com.ayoshiko.productivebeesgenesis.apiary;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiaryBatchUpgradeSnapshotTest {

	@Test
	void preparedProductionIsReusableOnlyWhileAllUpgradeAndRoutingSettingsMatch() {
		var slot = new BeeSlot();
		slot.setBeeData(new CompoundTag());
		var initial = new ApiaryBatchUpgradeSnapshot(1, false, false, 2F, false, false, false, false, false, false);
		var prepared = new ApiaryResourceProduction.Prepared(null, null, slot.getBeeData(), initial, 3,
				ProductiveBeesGenesis.RECIPE_VERSION.get());
		var sameSettings = new ApiaryBatchUpgradeSnapshot(1, false, false, 2F, false, false, false, false, false, false);
		assertTrue(prepared.valid(sameSettings, 3, slot));

		// 每次只切换一个设置，避免同时变化的字段掩盖遗漏的失效条件。
		for (var changed : List.of(
				new ApiaryBatchUpgradeSnapshot(2, false, false, 2F, false, false, false, false, false, false),
				new ApiaryBatchUpgradeSnapshot(1, true,  false, 2F, false, false, false, false, false, false),
				new ApiaryBatchUpgradeSnapshot(1, false, true,  2F, false, false, false, false, false, false),
				new ApiaryBatchUpgradeSnapshot(1, false, false, 3F, false, false, false, false, false, false),
				new ApiaryBatchUpgradeSnapshot(1, false, false, 2F, true,  false, false, false, false, false),
				new ApiaryBatchUpgradeSnapshot(1, false, false, 2F, false, true,  false, false, false, false),
				new ApiaryBatchUpgradeSnapshot(1, false, false, 2F, false, false, true,  false, false, false),
				new ApiaryBatchUpgradeSnapshot(1, false, false, 2F, false, false, false, true,  false, false),
				new ApiaryBatchUpgradeSnapshot(1, false, false, 2F, false, false, false, false, true,  false),
				new ApiaryBatchUpgradeSnapshot(1, false, false, 2F, false, false, false, false, false, true))) {
			assertFalse(prepared.valid(changed, 3, slot), changed::toString);
		}
	}
}
