package com.ayoshiko.productivebeesgenesis.mek.fluid;

import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.IMultiFluidTankHost;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeNbtKeys;
import mekanism.api.fluid.IExtendedFluidTank;
import mekanism.common.capabilities.holder.fluid.IFluidTankHolder;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.neoforged.neoforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** 多流体恢复先完成解码和容量布局，再一次替换内容与索引。 */
public final class MultiFluidTankNbtCodec {
	public static final String CONFLICTING_ATTACHMENT = "productivebeesgenesis_conflicting_fluid_attachment";

	private MultiFluidTankNbtCodec() {
	}

	public static void writeToNBT(MultiFluidTankHolder holder, CompoundTag nbt, HolderLookup.Provider provider) {
		Tag unresolved = holder.getUnresolvedSavedData();
		if (unresolved != null) {
			writeHeldInventory(nbt, unresolved);
			return;
		}
		writeToNBT(holder.getTanksInOrderForCodec(), nbt, provider);
	}

	public static void writeToNBT(List<IExtendedFluidTank> tanks, CompoundTag nbt, HolderLookup.Provider provider) {
		CompoundTag root = new CompoundTag();
		root.putInt("count", tanks.size());
		ListTag list = new ListTag();
		for (IExtendedFluidTank tank : tanks) {
			FluidStack fluid = tank.getFluid();
			if (fluid.isEmpty()) continue;
			CompoundTag entry = new CompoundTag();
			entry.put("fluidStack", fluid.save(provider));
			list.add(entry);
		}
		root.put("tanks", list);
		nbt.put(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS, root);
	}

	public static void readFromNBT(MultiFluidTankHolder holder, CompoundTag nbt, HolderLookup.Provider provider) {
		Tag raw = nbt.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS);
		if (raw == null) return;
		try {
			List<FluidStack> saved = decode(raw, provider);
			FluidStack[] layout = plan(saved, holder.getTanksInOrderForCodec());
			holder.restoreLayout(layout);
		} catch (RuntimeException invalid) {
			holder.preserveUnresolvedSavedData(snapshot(nbt));
		}
	}

	/** 存盘时保留 Mekanism 的原始槽号。单罐父类保存只写 0 号，不能据此丢掉其余罐。 */
	public static CompoundTag snapshot(CompoundTag nbt) {
		CompoundTag held = new CompoundTag();
		held.put(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS,
				nbt.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS).copy());
		if (nbt.contains(CONFLICTING_ATTACHMENT)) {
			held.put(CONFLICTING_ATTACHMENT, nbt.get(CONFLICTING_ATTACHMENT).copy());
		}
		if (nbt.contains("fluid_tanks")) {
			held.put("fluid_tanks", nbt.get("fluid_tanks").copy());
		} else if (nbt.contains("redstone", Tag.TAG_BYTE)) {
			// Mekanism 10.7 的世界存档必写 redstone，却会省略已抽空的原生罐。
			// 显式空列表把这项证据保留到拆装物品，防止按只有自定义库存的旧物品重放。
			held.put("fluid_tanks", new ListTag());
		}
		return held;
	}

	public static void writeHeldInventory(CompoundTag nbt, Tag held) {
		String key = MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS;
		if (held instanceof CompoundTag data && data.contains(key)) {
			nbt.put(key, data.get(key).copy());
			if (data.contains("fluid_tanks")) nbt.put("fluid_tanks", data.get("fluid_tanks").copy());
			if (data.contains(CONFLICTING_ATTACHMENT)) {
				nbt.put(CONFLICTING_ATTACHMENT, data.get(CONFLICTING_ATTACHMENT).copy());
			}
		} else {
			// 安装器失败时持有的是原始自定义记录。
			nbt.put(key, held.copy());
		}
	}

	/** 仅将已逐槽核对的完整保管库存作为物品附件，避免只带出 0 号罐。 */
	public static List<FluidStack> packedInventory(CompoundTag nbt, HolderLookup.Provider provider,
			IExtendedFluidTank primary, int count, OutputCustody custody) {
		if (nbt.contains(CONFLICTING_ATTACHMENT) || custody.localOutputBlocked()) return List.of();
		List<FluidStack> saved = verifiedEntries(nbt, provider, false);
		if (saved.isEmpty()) return List.of();
		ListTag nativeTanks = nbt.getList("fluid_tanks", Tag.TAG_COMPOUND);
		List<FluidStack> layout = new ArrayList<>(Collections.nCopies(count, FluidStack.EMPTY));
		for (int i = 0; i < saved.size(); i++) {
			int index = nativeTanks.getCompound(i).getInt("tank");
			if (index >= count || custody.localFluidBlocked(index)) return List.of();
			layout.set(index, saved.get(i));
		}
		return FluidStack.matches(layout.getFirst(), primary.getFluid()) ? layout : List.of();
	}

	private static List<FluidStack> verifiedEntries(CompoundTag nbt, HolderLookup.Provider provider, boolean allowPrimaryOnly) {
		if (!(nbt.get("fluid_tanks") instanceof ListTag nativeTanks) || nativeTanks.isEmpty()) return List.of();
		Tag raw = nbt.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS);
		List<FluidStack> saved;
		try {
			saved = decode(raw, provider);
		} catch (RuntimeException invalid) {
			// 缺失注册或损坏的记录仍由原始 NBT 保管，不发布不完整的附件。
			return List.of();
		}
		if (saved.size() != nativeTanks.size()
				&& !(allowPrimaryOnly && saved.size() > 1 && nativeTanks.size() == 1 && nativeTanks.getCompound(0).getInt("tank") == 0)) {
			return List.of();
		}
		int previous = -1;
		for (int i = 0; i < nativeTanks.size(); i++) {
			CompoundTag entry = nativeTanks.getCompound(i);
			int index = entry.getInt("tank");
			if (index <= previous || !matchesNativeEntry(entry, index, (CompoundTag) raw, i)) return List.of();
			previous = index;
		}
		return saved;
	}

	/** 物品附件可被实际取液。只有完整槽位布局提供的当前量才能替换打包前的库存。 */
	public static boolean applyPackedInventory(IMultiFluidTankHost host, IFluidTankHolder holder, List<IExtendedFluidTank> tanks,
			List<FluidStack> attached, CompoundTag nbt, HolderLookup.Provider provider) {
		if (nbt.contains(CONFLICTING_ATTACHMENT)) return true;
		Tag raw = nbt.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS);
		if (raw == null || isEmptyInventory(raw)) {
			return applyPackedSingle(host, holder, tanks, attached, nbt, provider);
		}
		List<FluidStack> saved = verifiedEntries(nbt, provider, attached.size() == 1);
		ListTag nativeTanks = nbt.getList("fluid_tanks", Tag.TAG_COMPOUND);
		if (saved.isEmpty()) {
			if (!nbt.contains("fluid_tanks")) return false;
			// 原生库存已与副本冲突。附件再被取液时，必须同时留下三份读数，不能让旧罐在下次拆机时重新出液。
			if (matchesHeldTanks(tanks, attached, nativeTanks, provider)) return true;
			return holdConflictingAttachment(host, holder, tanks, attached, nbt, provider);
		}
		boolean hasPrimary = nativeTanks.getCompound(0).getInt("tank") == 0;
		boolean primaryOnly = attached.size() == 1 && saved.size() == 1 && hasPrimary;
		if (attached.size() == 1 && !primaryOnly) {
			FluidStack only = attached.getFirst();
			long combined = combinedAmount(saved);
			if (FluidStack.isSameFluidSameComponents(only, saved.getFirst()) && only.getAmount() == combined) {
				return true;
			}
			// 同种单附件可能来自旧合成的总量，也可能只复制了首罐。异种流体不能合成，首罐余量才可单独核实。
			if (combined < 0 && hasPrimary && applyDrainedPrimary(host, holder, tanks, only, saved, nativeTanks, provider)) {
				return true;
			}
		} else if (primaryOnly || attached.size() == nbt.getCompound(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS).getInt("count")) {
			int ordinal = 0;
			OutputCustody custody = OutputCustody.of(host);
			boolean changed = false;
			boolean blocked = custody.localOutputBlocked();
			for (int i = 0; i < attached.size(); i++) {
				FluidStack prior = ordinal < saved.size() && nativeTanks.getCompound(ordinal).getInt("tank") == i
						? saved.get(ordinal++) : FluidStack.EMPTY;
				if (!FluidStack.matches(attached.get(i), prior)) {
					changed = true;
					if (!blocked && !canReplaceTank(custody, i, prior)) blocked = true;
				}
			}
			if (!changed) return true;
			if (!blocked) {
				if (tanks.size() == attached.size()) return false;
				if (tanks.size() == 1) {
					restoreChangedAttachment(host, tanks.getFirst(), attached, provider, custody);
				} else if (attached.size() == 1) {
					tanks.getFirst().setStackUnchecked(attached.getFirst().copy());
				} else {
					return holdConflictingAttachment(host, holder, tanks, attached, nbt, provider);
				}
				return true;
			}
		}
		return holdConflictingAttachment(host, holder, tanks, attached, nbt, provider);
	}

	private static boolean matchesHeldTanks(List<IExtendedFluidTank> tanks, List<FluidStack> attached,
			ListTag nativeTanks, HolderLookup.Provider provider) {
		for (int i = 0; i < Math.min(tanks.size(), attached.size()); i++) {
			if (!FluidStack.matches(tanks.get(i).getFluid(), attached.get(i))) return false;
		}
		if (attached.size() <= tanks.size()) return true;
		// 从多罐切到单罐时，父类只加载首罐。其余附件按原物理位置核对。
		int remaining = 0;
		for (int i = tanks.size(); i < attached.size(); i++) {
			if (!attached.get(i).isEmpty()) remaining++;
		}
		for (int i = 0; i < nativeTanks.size(); i++) {
			CompoundTag entry = nativeTanks.getCompound(i);
			int index = entry.getInt("tank");
			if (index < tanks.size() || index >= attached.size()) continue;
			FluidStack fluid = attached.get(index);
			if (fluid.isEmpty() || !matchesNativeEntry(entry, index, fluid.save(provider))) return false;
			remaining--;
		}
		return remaining == 0;
	}

	/** 旧单罐存回后可能只有 0 号原生记录。以物品里的剩余量替换首项，再沿原恢复规则分槽。 */
	private static boolean applyDrainedPrimary(IMultiFluidTankHost host, IFluidTankHolder holder,
			List<IExtendedFluidTank> tanks, FluidStack remaining, List<FluidStack> saved, ListTag nativeTanks,
			HolderLookup.Provider provider) {
		FluidStack before = saved.getFirst();
		if (FluidStack.matches(before, remaining)) return true;
		if (!remaining.isEmpty() && (!FluidStack.isSameFluidSameComponents(before, remaining)
				|| remaining.getAmount() > before.getAmount())) return false;
		OutputCustody custody = OutputCustody.of(host);
		if (!canReplaceTank(custody, 0, before)) return false;
		boolean complete = nativeTanks.size() == saved.size();
		if (holder instanceof MultiFluidTankHolder multi) {
			if (multi.hasUnresolvedSavedData()) return false;
			if (complete) {
				tanks.getFirst().setStackUnchecked(remaining.copy());
			} else {
				saved.set(0, remaining);
				multi.restoreLayout(plan(saved, tanks));
			}
			return true;
		}
		if (!complete && custody.blocked()) return false;
		// 完整原生记录可能有空洞，按原槽号更新，不能把末罐交接挪到其他位置。
		if (complete) {
			if (!(host.getOrphanedMultiFluidTanksNbt() instanceof CompoundTag held)) return false;
			ListTag physical = held.getList("fluid_tanks", Tag.TAG_COMPOUND);
			ListTag entries = held.getCompound(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS).getList("tanks", Tag.TAG_COMPOUND);
			if (remaining.isEmpty()) {
				physical.remove(0);
				entries.remove(0);
			} else {
				Tag stored = remaining.save(provider);
				physical.getCompound(0).put("stored", stored);
				entries.getCompound(0).put("fluidStack", stored.copy());
			}
			tanks.getFirst().setStackUnchecked(remaining.copy());
			if (restoreSingleTank(held, provider, tanks.getFirst(), custody)) host.setOrphanedMultiFluidTanksNbt(null);
		} else {
			saved.set(0, remaining);
			restoreChangedAttachment(host, tanks.getFirst(), saved, provider, custody);
		}
		return true;
	}

	/** 物品取液只更新附件。单罐切回多罐时，Mekanism 会跳过长度不等的附件，包括已经取空的首罐。 */
	private static boolean applyPackedSingle(IMultiFluidTankHost host, IFluidTankHolder holder, List<IExtendedFluidTank> tanks,
			List<FluidStack> attached, CompoundTag nbt, HolderLookup.Provider provider) {
		IExtendedFluidTank primary = tanks.getFirst();
		FluidStack before = primary.getFluid();
		Tag physical = nbt.get("fluid_tanks");
		boolean verified = physical == null || physical instanceof ListTag entries && (entries.isEmpty() && before.isEmpty()
				|| entries.size() == 1 && !before.isEmpty() && matchesNativeEntry(entries.getCompound(0), 0, before.save(provider)));
		OutputCustody custody = OutputCustody.of(host);
		if (verified && (FluidStack.matches(before, attached.getFirst()) || canReplaceTank(custody, 0, before))) {
			if (tanks.size() == attached.size()) return false;
			if (attached.size() == 1) {
				primary.setStackUnchecked(attached.getFirst().copy());
				return true;
			}
			if (tanks.size() == 1) {
				restoreChangedAttachment(host, primary, attached, provider, custody);
				return true;
			}
		}
		if (!nbt.contains(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS)) writeToNBT(List.of(primary), nbt, provider);
		return holdConflictingAttachment(host, holder, tanks, attached, nbt, provider);
	}

	/** 在附件覆盖前用拆机时的实际库存结算，不能把后续手动抽走的量计入未收余量。 */
	private static boolean canReplaceTank(OutputCustody custody, int index, FluidStack before) {
		if (custody.localOutputBlocked()) return false;
		if (!custody.localFluidBlocked(index)) return true;
		custody.localFluid(index).verifyLocalFluidReceipt(() -> before);
		return !custody.localFluidBlocked(index);
	}

	private static boolean holdConflictingAttachment(IMultiFluidTankHost host, IFluidTankHolder holder,
			List<IExtendedFluidTank> tanks, List<FluidStack> attached, CompoundTag nbt, HolderLookup.Provider provider) {
		CompoundTag held = snapshot(nbt);
		ListTag actual = new ListTag();
		for (FluidStack fluid : attached) actual.add(fluid.saveOptional(provider));
		held.put(CONFLICTING_ATTACHMENT, actual);
		if (holder instanceof MultiFluidTankHolder multi) multi.preserveUnresolvedSavedData(held);
		else host.setOrphanedMultiFluidTanksNbt(held);
		for (IExtendedFluidTank tank : tanks) tank.setStack(FluidStack.EMPTY);
		return true;
	}

	private static void restoreChangedAttachment(IMultiFluidTankHost host, IExtendedFluidTank tank,
			List<FluidStack> attached, HolderLookup.Provider provider, OutputCustody custody) {
		CompoundTag nbt = new CompoundTag();
		CompoundTag root = new CompoundTag();
		ListTag entries = new ListTag();
		ListTag nativeTanks = new ListTag();
		for (int i = 0; i < attached.size(); i++) {
			FluidStack fluid = attached.get(i);
			if (fluid.isEmpty()) continue;
			Tag stored = fluid.save(provider);
			CompoundTag entry = new CompoundTag();
			entry.put("fluidStack", stored);
			entries.add(entry);
			CompoundTag physical = new CompoundTag();
			physical.putInt("tank", i);
			physical.put("stored", stored.copy());
			nativeTanks.add(physical);
		}
		root.putInt("count", attached.size());
		root.put("tanks", entries);
		nbt.put(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS, root);
		nbt.put("fluid_tanks", nativeTanks);
		tank.setStackUnchecked(attached.getFirst().copy());
		boolean restored = entries.isEmpty() || restoreSingleTank(nbt, provider, tank, custody);
		host.setOrphanedMultiFluidTanksNbt(restored ? null : nbt);
	}

	/** 单罐只承接能与原生物理槽逐项核对的完整快照，不能从旧副本补回已提取的部分。 */
	public static boolean restoreSingleTank(CompoundTag nbt, HolderLookup.Provider provider, IExtendedFluidTank tank,
			OutputCustody custody) {
		if (nbt.contains(CONFLICTING_ATTACHMENT)) {
			tank.setStack(FluidStack.EMPTY);
			return false;
		}
		List<FluidStack> saved = verifiedEntries(nbt, provider, false);
		if (saved.isEmpty()) return false;
		ListTag nativeTanks = nbt.getList("fluid_tanks", Tag.TAG_COMPOUND);
		boolean hasPrimary = nativeTanks.getCompound(0).getInt("tank") == 0;
		FluidStack first = saved.getFirst();
		if (!FluidStack.matches(tank.getFluid(), hasPrimary ? first : FluidStack.EMPTY)) return false;
		// 在合并或保管前用原罐读数核实交接。尾罐的已知余量仍由原位置持有。
		if (hasPrimary && saved.size() == 1 && first.getAmount() <= tank.getCapacity()) return true;
		if (custody.localOutputBlocked() || !hasPrimary && custody.localFluidBlocked(0)) return false;
		boolean verified = true;
		for (int i = 0; i < nativeTanks.size(); i++) {
			int index = nativeTanks.getCompound(i).getInt("tank");
			if (!canReplaceTank(custody, index, saved.get(i))) verified = false;
		}
		long total = combinedAmount(saved);
		if (!verified || total <= 0 || total > tank.getCapacity()) return false;
		tank.setStack(first.copyWithAmount((int) total));
		return true;
	}

	private static long combinedAmount(List<FluidStack> saved) {
		long total = 0;
		for (FluidStack fluid : saved) {
			if (!FluidStack.isSameFluidSameComponents(saved.getFirst(), fluid)) return -1;
			total += fluid.getAmount();
		}
		return total;
	}

	private static boolean matchesNativeEntry(CompoundTag entry, int index, CompoundTag raw, int ordinal) {
		int count = raw.contains("count") ? raw.getInt("count") : 1;
		return index >= 0 && index < count && matchesNativeEntry(entry, index,
				raw.getList("tanks", Tag.TAG_COMPOUND).getCompound(ordinal).get("fluidStack"));
	}

	public static boolean matchesNativeEntry(CompoundTag entry, int index, Tag stored) {
		// Mekanism 使用 byte，Evolved Mekanism 的 ContainerTypeMixin 改用 int。读 int 避免越界编号被截断。
		return entry.size() == 2 && (entry.contains("tank", Tag.TAG_BYTE) || entry.contains("tank", Tag.TAG_INT))
				&& entry.getInt("tank") == index && stored.equals(entry.get("stored"));
	}

	/** 仅用于已经执行过父类加载的工厂。安装器和旧物品仍按其独立的自定义库存恢复。 */
	public static void restoreFactory(MultiFluidTankHolder holder, CompoundTag nbt, HolderLookup.Provider provider,
			boolean pendingOutput) {
		Tag raw = nbt.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS);
		if (nbt.contains(CONFLICTING_ATTACHMENT)) {
			holder.preserveUnresolvedSavedData(snapshot(nbt));
			for (IExtendedFluidTank tank : holder.getTanksInOrderForCodec()) tank.setStack(FluidStack.EMPTY);
			return;
		}
		if (raw == null || isEmptyInventory(raw)) {
			holder.acceptNativeInventory();
			return;
		}
		if (!nbt.contains("fluid_tanks") && !nbt.contains("redstone", Tag.TAG_BYTE)) {
			holder.readFromNBT(nbt, provider);
			return;
		}
		try {
			List<FluidStack> saved = decode(raw, provider);
			ListTag nativeTanks = nbt.getList("fluid_tanks", Tag.TAG_COMPOUND);
			List<IExtendedFluidTank> tanks = holder.getTanksInOrderForCodec();
			if (nativeTanks.size() == saved.size() && !saved.isEmpty()) {
				int previous = -1;
				for (int i = 0; i < nativeTanks.size(); i++) {
					CompoundTag entry = nativeTanks.getCompound(i);
					int index = entry.getInt("tank");
					if (index <= previous || index >= tanks.size() || !matchesNativeEntry(entry, index, (CompoundTag) raw, i)
							|| !FluidStack.matches(tanks.get(index).getFluid(), saved.get(i))) {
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
					&& FluidStack.matches(tanks.getFirst().getFluid(), saved.getFirst())) {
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
			saved.add(FluidStack.parse(provider, entry.getCompound("fluidStack")).orElseThrow());
		}
		return saved;
	}

	/** 单个保存条目可跨多个罐；完整组件相同才合并，不经 int 总量累加。 */
	public static FluidStack[] plan(List<FluidStack> saved, List<IExtendedFluidTank> tanks) {
		FluidStack[] layout = new FluidStack[tanks.size()];
		java.util.Arrays.fill(layout, FluidStack.EMPTY);
		for (FluidStack stack : saved) {
			long remaining = stack.getAmount();
			for (int pass = 0; pass < 2 && remaining > 0; pass++) {
				for (int index = 0; index < layout.length && remaining > 0; index++) {
					FluidStack current = layout[index];
					if (pass == 0 && (current.isEmpty() || !FluidStack.isSameFluidSameComponents(current, stack))) continue;
					if (pass == 1 && !current.isEmpty()) continue;
					int held = current.isEmpty() ? 0 : current.getAmount();
					int amount = (int) Math.min(remaining, Math.max(0L, (long) tanks.get(index).getCapacity() - held));
					if (amount <= 0) continue;
					layout[index] = stack.copyWithAmount(held + amount);
					remaining -= amount;
				}
			}
			if (remaining > 0) throw new IllegalArgumentException("Stored fluid exceeds target capacity");
		}
		return layout;
	}
}
