package com.ayoshiko.productivebeesgenesis.network;

import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;

import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static com.ayoshiko.productivebeesgenesis.network.NetworkSecurityConstants.MAX_AE_INPUT_FILTER_SLOTS;
import static com.ayoshiko.productivebeesgenesis.network.NetworkSecurityConstants.MAX_FILTER_ENTRY_LENGTH;

/**
	 * 服务端 → 客户端：同步 per-tile AE2 输入过滤器的完整条目列表
	 * <br/>
	 * 携带 {@link BlockPos}、过滤模式 ordinal、精确模式标志和非空条目列表（含位置索引）。
	 * <p>
	 * <b>V15 变更</b>：
	 * <ul>
	 *   <li>从 {@code List<String> entries} 改为 {@code List<Integer> indices} +
	 *       {@code List<String> entries} 两个并行数组，携带槽位位置信息</li>
	 *   <li>仅同步非空槽位，客户端按 index 写入固定大小数组，保留位置固定语义</li>
	 * </ul>
	 * <p>
	 * <b>V13 变更</b>：
	 * <ul>
	 *   <li>entries 从 {@code List<ResourceLocation>} 改为 {@code List<String>}，
	 *       支持 #block 后缀（精确模式下区分蜜脾和蜜脾块）</li>
	 *   <li>新增 preciseMode 字段，同步精确模式开关状态</li>
	 * </ul>
	 * <p>
	 * <b>设计原因</b>：Mekanism 的 {@code SyncableInt}/{@code SyncableBoolean} 等 container tracker
	 * 仅支持原子类型同步，无法同步集合数据。故服务端在条目增删、模式切换、GUI 打开时推送此包。
	 *
	 * @param pos         方块坐标
	 * @param filterMode  过滤模式 ordinal（0=DISABLED, 1=WHITELIST, 2=BLACKLIST）
	 * @param preciseMode 精确模式（true=区分蜜脾/蜜脾块）
	 * @param indices     非空槽位的 index 列表（与 entries 平行）
	 * @param entries     非空槽位的 entry 字符串列表（与 indices 平行，可能含 #block 后缀）
	 * @param amounts     直连条目的每次拉取数量（与 entries 平行，非直连条目为 0）
	 * @param reserveAmounts 直连条目的网络库存保留量（与 entries 平行，非直连条目为 0）
	 * @param unlimited    直连条目的无限提供状态（与 entries 平行，非直连条目为 false）
	 * @param networkStock 直连条目的库存模式状态（与 entries 平行，非直连条目为 false）
 * @param processable  该条目配置的物品本机能否加工（与 entries 平行，仅用于界面灰显提示）
	 * @param globalNetworkStock 是否对所有过滤器允许的蜜脾应用默认库存保留
	 * @param globalReserveAmount 过滤器级默认库存保留量
	 */
public record SyncAeInputFilterEntriesPayload(
		BlockPos pos,
		int filterMode,
		boolean preciseMode,
		List<Integer> indices,
	List<String> entries,
	List<Long> amounts,
	List<Long> reserveAmounts,
	List<Long> visibleAmounts,
	List<Boolean> unlimited,
	List<Boolean> networkStock,
	List<Boolean> processable,
	boolean unlimitedAllFallback,
	boolean globalNetworkStock,
	long globalReserveAmount
)  {

	/** Backward-compatible constructor for callers that do not provide stock metadata. */
	public SyncAeInputFilterEntriesPayload(BlockPos pos, int filterMode, boolean preciseMode,
			List<Integer> indices, List<String> entries) {
		this(pos, filterMode, preciseMode, indices, entries,
				Collections.nCopies(entries.size(), 0L),
				Collections.nCopies(entries.size(), 0L),
				Collections.nCopies(entries.size(), 0L),
				Collections.nCopies(entries.size(), false),
				Collections.nCopies(entries.size(), false),
				Collections.nCopies(entries.size(), true), false, false, 0L);
	}

	boolean validEntries() {
		int count = entries.size();
		if (count > MAX_AE_INPUT_FILTER_SLOTS || indices.size() != count || amounts.size() != count
				|| reserveAmounts.size() != count || visibleAmounts.size() != count || unlimited.size() != count
				|| networkStock.size() != count || processable.size() != count) return false;
		var occupied = new BitSet();
		for (int i = 0; i < count; i++) {
			int index = indices.get(i);
			if (index < 0 || index >= MAX_AE_INPUT_FILTER_SLOTS || occupied.get(index)
					|| entries.get(i).length() > MAX_FILTER_ENTRY_LENGTH) return false;
			occupied.set(index);
		}
		return true;
	}

	public static SyncAeInputFilterEntriesPayload decode(FriendlyByteBuf buf) {
		return new SyncAeInputFilterEntriesPayload(buf.readBlockPos(), buf.readVarInt(), buf.readBoolean(),
				PacketIO.readList(buf, buf::readVarInt, MAX_AE_INPUT_FILTER_SLOTS),
				PacketIO.readList(buf, () -> buf.readUtf(MAX_FILTER_ENTRY_LENGTH), MAX_AE_INPUT_FILTER_SLOTS),
				PacketIO.readList(buf, buf::readVarLong, MAX_AE_INPUT_FILTER_SLOTS),
				PacketIO.readList(buf, buf::readVarLong, MAX_AE_INPUT_FILTER_SLOTS),
				PacketIO.readList(buf, buf::readVarLong, MAX_AE_INPUT_FILTER_SLOTS),
				PacketIO.readList(buf, buf::readBoolean, MAX_AE_INPUT_FILTER_SLOTS),
				PacketIO.readList(buf, buf::readBoolean, MAX_AE_INPUT_FILTER_SLOTS),
				PacketIO.readList(buf, buf::readBoolean, MAX_AE_INPUT_FILTER_SLOTS),
				buf.readBoolean(), buf.readBoolean(), buf.readVarLong());
	}

	public void encode(FriendlyByteBuf buf) {
		buf.writeBlockPos(pos);
		buf.writeVarInt(filterMode);
		buf.writeBoolean(preciseMode);
		PacketIO.writeList(buf, indices, buf::writeVarInt, MAX_AE_INPUT_FILTER_SLOTS);
		PacketIO.writeList(buf, entries, value -> buf.writeUtf(value, MAX_FILTER_ENTRY_LENGTH), MAX_AE_INPUT_FILTER_SLOTS);
		PacketIO.writeList(buf, amounts, buf::writeVarLong, MAX_AE_INPUT_FILTER_SLOTS);
		PacketIO.writeList(buf, reserveAmounts, buf::writeVarLong, MAX_AE_INPUT_FILTER_SLOTS);
		PacketIO.writeList(buf, visibleAmounts, buf::writeVarLong, MAX_AE_INPUT_FILTER_SLOTS);
		PacketIO.writeList(buf, unlimited, buf::writeBoolean, MAX_AE_INPUT_FILTER_SLOTS);
		PacketIO.writeList(buf, networkStock, buf::writeBoolean, MAX_AE_INPUT_FILTER_SLOTS);
		PacketIO.writeList(buf, processable, buf::writeBoolean, MAX_AE_INPUT_FILTER_SLOTS);
		buf.writeBoolean(unlimitedAllFallback);
		buf.writeBoolean(globalNetworkStock);
		buf.writeVarLong(globalReserveAmount);
	}
}
