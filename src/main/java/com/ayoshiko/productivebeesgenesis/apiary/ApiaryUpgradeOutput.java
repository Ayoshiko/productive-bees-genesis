package com.ayoshiko.productivebeesgenesis.apiary;

import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import mekanism.api.inventory.IInventorySlot;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 高级工厂的每页列数可能变少。安装前和实际恢复使用同一份只读布局规则。 */
public final class ApiaryUpgradeOutput {
	private ApiaryUpgradeOutput() {
	}

	static boolean fits(TileEntityMekApiary source, TileEntityMekApiary target) {
		return !source.machineInventory().blocked() && !source.upgradeRecovery().blocked()
				&& source.getBeeSlotCount() <= target.getBeeSlotCount()
				&& source.getFeederSlots().size() <= target.getFeederSlots().size()
				&& source.getFluidTank().getFluidAmount() <= target.getFluidTank().getCapacity()
				&& plan(source.getOutputSlots().stream().map(IInventorySlot::getStack).toList(),
						target.getOutputSlots(), OutputCustody.of(source)) != null;
	}

	@Nullable
	public static List<ItemStack> plan(List<ItemStack> source, List<? extends IInventorySlot> slots, OutputCustody custody) {
		List<ItemStack> result = new ArrayList<>(Collections.nCopies(slots.size(), ItemStack.EMPTY));
		// 与 Mekanism 的 NBT 恢复相同，原有超堆叠不按新安装上限截断或拆散。
		for (int i = 0; i < Math.min(source.size(), slots.size()); i++) {
			result.set(i, source.get(i).copy());
		}
		for (int tail = slots.size(); tail < source.size(); tail++) {
			if (custody.hasLocalItemRequest(tail) || custody.localOutputBlocked()) return null;
			ItemStack item = source.get(tail);
			if (item.isEmpty()) continue;
			int remaining = item.getCount();
			for (int pass = 0; pass < 2 && remaining > 0; pass++) {
				for (int i = 0; i < slots.size() && remaining > 0; i++) {
					ItemStack current = result.get(i);
					if (current.isEmpty() != (pass == 1) || custody.hasLocalItemRequest(i)
							|| !current.isEmpty() && !ItemStack.isSameItemSameTags(current, item)) continue;
					int moved = current.isEmpty() ? remaining : Math.min(remaining, slots.get(i).getLimit(item) - current.getCount());
					if (moved <= 0) continue;
					result.set(i, item.copyWithCount(current.getCount() + moved));
					remaining -= moved;
				}
			}
			if (remaining > 0) return null;
		}
		return result;
	}
}
