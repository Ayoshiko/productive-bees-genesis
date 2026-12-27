package com.ayoshiko.productivebeesgenesis.mek.fluid;

import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeNbtKeys;
import com.ayoshiko.productivebeesgenesis.mek.MekSavedSlot;
import com.ayoshiko.productivebeesgenesis.port.ForgeNbt;
import com.ayoshiko.productivebeesgenesis.util.ForgeFluidStacks;
import mekanism.api.NBTConstants;
import mekanism.api.fluid.IExtendedFluidTank;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 多流体恢复先完成解码和容量布局，再一次替换内容与索引。 */
public final class MultiFluidTankNbtCodec {
	private MultiFluidTankNbtCodec() {
	}

	public static void writeToNBT(MultiFluidTankHolder holder, CompoundTag nbt, HolderLookup.Provider provider) {
		Tag unresolved = holder.getUnresolvedSavedData();
		if (unresolved != null) {
			writeHeldInventory(nbt, unresolved);
			return;
		}
		nbt.put(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS,
				encode(holder.getTanksInOrderForCodec().stream().map(IExtendedFluidTank::getFluid).toList()));
	}

	public static CompoundTag encode(List<FluidStack> fluids) {
		CompoundTag root = new CompoundTag();
		root.putInt("count", fluids.size());
		ListTag list = new ListTag();
		for (FluidStack fluid : fluids) {
			if (fluid.isEmpty()) continue;
			CompoundTag entry = new CompoundTag();
			entry.put("fluidStack", fluid.writeToNBT(new CompoundTag()).copy());
			list.add(entry);
		}
		root.put("tanks", list);
		return root;
	}

	public static void readFromNBT(MultiFluidTankHolder holder, CompoundTag nbt, HolderLookup.Provider provider) {
		Tag raw = nbt.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS);
		if (raw == null) return;
		try {
			List<FluidStack> saved = decode(raw, provider);
			List<Integer> positions = nbt.contains(NBTConstants.FLUID_TANKS)
					? matchingPositions((CompoundTag) raw, nbt.get(NBTConstants.FLUID_TANKS), saved.size(), Integer.MAX_VALUE)
					: List.of();
			FluidStack[] layout = plan(saved, holder.getTanksInOrderForCodec(), positions);
			holder.restoreLayout(layout);
		} catch (RuntimeException invalid) {
			holder.preserveUnresolvedSavedData(snapshot(nbt));
		}
	}

	private static List<Integer> matchingPositions(CompoundTag raw, Tag nativeData, int expected, int maxTanks) {
		if (!(nativeData instanceof ListTag entries) || entries.size() != expected) {
			throw new IllegalArgumentException("Conflicting saved fluid inventories");
		}
		List<Integer> positions = new ArrayList<>(expected);
		int previous = -1;
		for (int i = 0; i < expected; i++) {
			CompoundTag entry = entries.getCompound(i);
			int index = MekSavedSlot.index(entry, NBTConstants.TANK);
			if (index <= previous || index >= maxTanks || !matchesNativeEntry(entry, index, raw, i)) {
				throw new IllegalArgumentException("Conflicting saved fluid at tank " + index);
			}
			positions.add(index);
			previous = index;
		}
		return positions;
	}

	/** 存盘时保留 Mekanism 的原始槽号。单罐父类保存只写 0 号，不能据此丢掉其余罐。 */
	public static CompoundTag snapshot(CompoundTag nbt) {
		CompoundTag held = new CompoundTag();
		String key = MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS;
		if (nbt.contains(key)) held.put(key, nbt.get(key).copy());
		if (nbt.contains(NBTConstants.FLUID_TANKS)) {
			held.put(NBTConstants.FLUID_TANKS, nbt.get(NBTConstants.FLUID_TANKS).copy());
		} else if (nbt.contains(NBTConstants.REDSTONE, Tag.TAG_BYTE)) {
			// Mekanism 10.4 的世界存档必写 redstone，却会省略已抽空的原生罐。
			// 显式空列表把这项证据保留到拆装物品，防止按只有自定义库存的旧物品重放。
			held.put(NBTConstants.FLUID_TANKS, new ListTag());
		}
		return held;
	}

	public static void writeHeldInventory(CompoundTag nbt, Tag held) {
		String key = MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS;
		if (held instanceof CompoundTag data && (data.contains(key) || data.contains(NBTConstants.FLUID_TANKS))) {
			if (data.contains(key)) nbt.put(key, data.get(key).copy());
			else nbt.remove(key);
			if (data.contains(NBTConstants.FLUID_TANKS)) nbt.put(NBTConstants.FLUID_TANKS, data.get(NBTConstants.FLUID_TANKS).copy());
		} else {
			// 安装器失败时持有的是原始自定义记录。
			nbt.put(key, held.copy());
		}
	}

	/** 先逐项核实原生罐及旧副本，再按原位置结算回执，最后才能合并相同流体。 */
	public static boolean restoreSingleTank(CompoundTag nbt, HolderLookup.Provider provider, IExtendedFluidTank tank,
			OutputCustody custody, int maxTanks) {
		Tag raw = nbt.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS);
		if (raw == null || isEmptyInventory(raw)) {
			if (!matchesNativeInventory(nbt.get(NBTConstants.FLUID_TANKS), List.of(tank))) return false;
			if (raw == null || custody.fluidRequestsFit(1)) return true;
			return verifyReceipts(custody, Math.min(maxTanks, ((CompoundTag) raw).getInt("count")), List.of(), List.of());
		}
		if (!(nbt.get(NBTConstants.FLUID_TANKS) instanceof ListTag nativeTanks) || nativeTanks.isEmpty()) return false;
		List<FluidStack> saved;
		List<Integer> positions;
		try {
			saved = decode(raw, provider);
			positions = matchingPositions((CompoundTag) raw, nativeTanks, saved.size(), maxTanks);
		} catch (RuntimeException invalid) {
			return false;
		}
		boolean hasPrimary = positions.get(0) == 0;
		FluidStack first = saved.get(0);
		if (!ForgeFluidStacks.matches(tank.getFluid(), hasPrimary ? first : FluidStack.EMPTY)) return false;
		if (hasPrimary && saved.size() == 1 && first.getAmount() <= tank.getCapacity() && custody.fluidRequestsFit(1)) return true;
		if (custody.localOutputBlocked()) return false;
		long total = 0;
		for (FluidStack fluid : saved) {
			if (!ForgeFluidStacks.isSameFluid(first, fluid)) return false;
			total += fluid.getAmount();
			if (total > tank.getCapacity()) return false;
		}
		int sourceCount = raw instanceof CompoundTag root && root.contains("count") ? root.getInt("count") : 1;
		if (!verifyReceipts(custody, Math.min(maxTanks, sourceCount), positions, saved)) return false;
		tank.setStack(ForgeFluidStacks.copyWithAmount(first, (int) total));
		return true;
	}

	private static boolean verifyReceipts(OutputCustody custody, int count, List<Integer> positions, List<FluidStack> saved) {
		if (!custody.fluidRequestsFit(count)) return false;
		for (int index = 0; index < count; index++) {
			if (!custody.localFluidBlocked(index)) continue;
			int ordinal = positions.indexOf(index);
			FluidStack before = ordinal < 0 ? FluidStack.EMPTY : saved.get(ordinal);
			custody.localFluid(index).verifyLocalFluidReceipt(() -> before);
			if (custody.localFluidBlocked(index)) return false;
		}
		return true;
	}

	public static boolean matchesNativeEntry(CompoundTag entry, int index, CompoundTag raw, int ordinal) {
		int count = raw.contains("count") ? raw.getInt("count") : 1;
		return index >= 0 && index < count && matchesNativeEntry(entry, index,
				raw.getList("tanks", Tag.TAG_COMPOUND).getCompound(ordinal).get("fluidStack"));
	}

	public static boolean matchesNativeEntry(CompoundTag entry, int index, Tag stored) {
		return entry.size() == 2 && index >= 0 && MekSavedSlot.index(entry, NBTConstants.TANK) == index
				&& stored != null && stored.equals(entry.get(NBTConstants.STORED));
	}

	/** 10.4 会用 getByte 读罐位并覆盖重复槽。没有自定义副本时也要核对原始位置、数量和标签。 */
	public static boolean matchesNativeInventory(Tag raw, List<IExtendedFluidTank> tanks) {
		if (raw == null) return true;
		if (!(raw instanceof ListTag entries) || entries.size() > tanks.size()) return false;
		int ordinal = 0;
		for (int index = 0; index < tanks.size(); index++) {
			var tank = tanks.get(index);
			if (tank.isEmpty()) continue;
			if (ordinal >= entries.size() || tank.getFluidAmount() > tank.getCapacity()
					|| !matchesNativeEntry(entries.getCompound(ordinal++), index, tank.getFluid().writeToNBT(new CompoundTag()))) {
				return false;
			}
		}
		return ordinal == entries.size();
	}

	/** 仅用于已经执行过父类加载的工厂。安装器和旧物品仍按其独立的自定义库存恢复。 */
	public static void restoreFactory(MultiFluidTankHolder holder, CompoundTag nbt, HolderLookup.Provider provider,
			boolean pendingOutput) {
		Tag raw = nbt.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS);
		if (raw == null || isEmptyInventory(raw)) {
			if (matchesNativeInventory(nbt.get(NBTConstants.FLUID_TANKS), holder.getTanksInOrderForCodec())) {
				holder.acceptNativeInventory();
			} else {
				holder.preserveUnresolvedSavedData(snapshot(nbt));
			}
			return;
		}
		if (!nbt.contains(NBTConstants.FLUID_TANKS) && !nbt.contains(NBTConstants.REDSTONE, Tag.TAG_BYTE)) {
			if (pendingOutput) holder.preserveUnresolvedSavedData(snapshot(nbt));
			else holder.readFromNBT(nbt, provider);
			return;
		}
		try {
			List<FluidStack> saved = decode(raw, provider);
			ListTag nativeTanks = nbt.getList(NBTConstants.FLUID_TANKS, Tag.TAG_COMPOUND);
			List<IExtendedFluidTank> tanks = holder.getTanksInOrderForCodec();
			if (nativeTanks.size() == saved.size() && !saved.isEmpty()) {
				int previous = -1;
				for (int i = 0; i < nativeTanks.size(); i++) {
					CompoundTag entry = nativeTanks.getCompound(i);
					int index = MekSavedSlot.index(entry, NBTConstants.TANK);
					if (index <= previous || index >= tanks.size() || !matchesNativeEntry(entry, index, (CompoundTag) raw, i)
							|| !ForgeFluidStacks.matches(tanks.get(index).getFluid(), saved.get(i))) {
						throw new IllegalArgumentException("Conflicting saved fluid at tank " + index);
					}
					previous = index;
				}
				holder.acceptNativeInventory();
				return;
			}
			// 旧单罐版本存回时仅留下 0 号。首项完整一致才可恢复仅存于副本的其余项。
			if (!pendingOutput && saved.size() > 1 && nativeTanks.size() == 1
					&& matchesNativeEntry(nativeTanks.getCompound(0), 0, (CompoundTag) raw, 0)
					&& ForgeFluidStacks.matches(tanks.get(0).getFluid(), saved.get(0))) {
				holder.restoreLayout(plan(saved, tanks));
				return;
			}
		} catch (RuntimeException invalid) {
			// 原始库存和物理槽位一起保管，缺失依赖恢复后可重新核对。
			holder.preserveUnresolvedSavedData(snapshot(nbt));
			return;
		}
		holder.preserveUnresolvedSavedData(snapshot(nbt));
	}

	/** 已发布空罐也会写出槽数和空列表。损坏或未知格式仍须保管。 */
	public static boolean isEmptyInventory(Tag raw) {
		return raw instanceof CompoundTag root && root.size() == 2
				&& root.contains("count", Tag.TAG_INT) && root.getInt("count") >= 0
				&& root.get("tanks") instanceof ListTag entries && entries.isEmpty();
	}

	/** 安装器也使用相同的完整解码；缺失注册或未知字段不能当空库存。 */
	public static List<FluidStack> decode(Tag raw, HolderLookup.Provider provider) {
		if (!(raw instanceof CompoundTag root) || !Set.of("count", "tanks").containsAll(root.getAllKeys())
				|| !(root.get("tanks") instanceof ListTag entries)
				|| !entries.isEmpty() && entries.getElementType() != Tag.TAG_COMPOUND)
			throw new IllegalArgumentException("Invalid stored fluid inventory");
		if (root.contains("count")) {
			if (!root.contains("count", Tag.TAG_INT) || root.getInt("count") < entries.size())
				throw new IllegalArgumentException("Invalid stored fluid count");
		} else if (entries.size() != 1) {
			// 已发布的基础机升级快照仅省略单个非空罐的 count。
			throw new IllegalArgumentException("Invalid legacy single-tank inventory");
		}
		List<FluidStack> saved = new ArrayList<>(entries.size());
		for (Tag value : entries) {
			CompoundTag entry = (CompoundTag) value;
			if (!Set.of("fluidStack").containsAll(entry.getAllKeys()) || !entry.contains("fluidStack", Tag.TAG_COMPOUND))
				throw new IllegalArgumentException("Invalid stored fluid entry");
			saved.add(decodeFluid(entry.get("fluidStack")));
		}
		return saved;
	}

	/** Forge 读取时会忽略未知字段或将错误类型窄化，必须能无损写回才可丢弃原始记录。 */
	public static FluidStack decodeFluid(Tag stored) {
		FluidStack stack = ForgeNbt.readFluid(stored).orElseThrow();
		if (!stack.writeToNBT(new CompoundTag()).equals(stored)) throw new IllegalArgumentException("Invalid fluid stack");
		return stack.copy();
	}

	/** 单个保存条目可跨多个罐；完整组件相同才合并，不经 int 总量累加。 */
	public static FluidStack[] plan(List<FluidStack> saved, List<IExtendedFluidTank> tanks) {
		return plan(saved, tanks, List.of());
	}

	/** 合成升级优先保留物理槽，避免把稀疏库存和对应的本地回执拆开。 */
	public static FluidStack[] plan(List<FluidStack> saved, List<IExtendedFluidTank> tanks, List<Integer> positions) {
		if (!positions.isEmpty() && positions.size() != saved.size()) throw new IllegalArgumentException("Invalid tank positions");
		FluidStack[] layout = new FluidStack[tanks.size()];
		java.util.Arrays.fill(layout, FluidStack.EMPTY);
		for (int ordinal = 0; ordinal < saved.size(); ordinal++) {
			FluidStack stack = saved.get(ordinal);
			long remaining = stack.getAmount();
			int preferred = positions.isEmpty() ? -1 : positions.get(ordinal);
			if (preferred >= 0 && preferred < layout.length) {
				remaining = place(tanks, layout, preferred, stack, remaining);
			}
			for (int pass = 0; pass < 2 && remaining > 0; pass++) {
				for (int index = 0; index < layout.length && remaining > 0; index++) {
					if (index == preferred || layout[index].isEmpty() != (pass == 1)) continue;
					remaining = place(tanks, layout, index, stack, remaining);
				}
			}
			if (remaining > 0) throw new IllegalArgumentException("Stored fluid exceeds target capacity");
		}
		return layout;
	}

	private static long place(List<IExtendedFluidTank> tanks, FluidStack[] layout, int index, FluidStack stack, long remaining) {
		FluidStack current = layout[index];
		if (!current.isEmpty() && !ForgeFluidStacks.isSameFluid(current, stack)) return remaining;
		int held = current.getAmount();
		int amount = (int) Math.min(remaining, Math.max(0L, (long) tanks.get(index).getCapacity() - held));
		if (amount > 0) layout[index] = ForgeFluidStacks.copyWithAmount(stack, held + amount);
		return remaining - amount;
	}
}
