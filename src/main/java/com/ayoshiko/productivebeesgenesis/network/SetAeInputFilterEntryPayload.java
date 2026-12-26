package com.ayoshiko.productivebeesgenesis.network;

import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.Optional;

/**
	 * 客户端 → 服务端：添加、移除或清空 per-tile AE2 输入过滤条目
	 * <br/>
	 * 携带 {@link BlockPos}、操作类型、目标 slotIndex 和蜜蜂类型信息，
	 * 服务端校验后通过 {@code productivebeesgenesis$getAeInputFilter()} 获取过滤器执行操作。
	 * <p>
	 * <b>V13 变更</b>：添加 slotIndex（位置固定模式）和 isBlock（精确模式区分蜜脾/蜜脾块）。
	 * <ul>
	 *   <li>ADD：在 slotIndex 位置放置条目（beeType + isBlock）</li>
	 *   <li>REMOVE：移除 slotIndex 位置的条目</li>
	 *   <li>CLEAR：清空所有条目</li>
	 *   <li>TOGGLE_UNLIMITED：切换直连条目的无限提供状态</li>
	 *   <li>TOGGLE_NETWORK_STOCK：切换直连条目的库存模式</li>
	 * </ul>
	 *
	 * @param pos       方块坐标
	 * @param beeType   蜜蜂类型 ID（CLEAR/REMOVE 时可为 empty）
	 * @param isBlock   是否为蜜脾块（仅 ADD 时有意义）
	 * @param slotIndex 目标 slot 位置（0-based，仅 ADD/REMOVE 时有意义）
	 * @param operation 操作类型（ADD/REMOVE/CLEAR）
	 */
public record SetAeInputFilterEntryPayload(
		BlockPos pos,
		Optional<ResourceLocation> beeType,
		Optional<String> directKey,
		boolean isBlock,
		int slotIndex,
		OperationType operation
)  {

	public SetAeInputFilterEntryPayload(BlockPos pos, Optional<ResourceLocation> beeType, boolean isBlock,
			int slotIndex, OperationType operation) {
		this(pos, beeType, Optional.empty(), isBlock, slotIndex, operation);
	}

	/** 操作类型枚举 */
	public enum OperationType {
		/** 在 slotIndex 位置放置条目 */
		ADD,
		/** 移除 slotIndex 位置的条目 */
		REMOVE,
		/** 清空所有过滤条目 */
		CLEAR,
		/** 切换指定直连条目的无限提供状态 */
		TOGGLE_UNLIMITED,
		/** 切换指定直连条目的 AE2 库存保留模式 */
		TOGGLE_NETWORK_STOCK;

		private static final OperationType[] VALUES = values();

		/**
		 * 通过 ordinal 查找枚举（带边界保护）。
		 * <p>
		 * 当网络传输的 ordinal 超出枚举值范围（如协议版本不一致或恶意构造的数据包）时，
		 * 回退到 {@link #ADD} 而非抛出 {@link ArrayIndexOutOfBoundsException}，避免服务端崩溃。
		 *
		 * @param ordinal 枚举序号
		 * @return 对应的枚举值；越界时返回 {@link #ADD}
		 */
		public static OperationType fromOrdinal(int ordinal) {
			return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : ADD;
		}
	}

	public static SetAeInputFilterEntryPayload decode(FriendlyByteBuf buf) {
		BlockPos pos = buf.readBlockPos();
		Optional<ResourceLocation> beeType = Optional.empty();
		if (buf.readBoolean()) {
			ResourceLocation key = ResourceLocation.tryParse(buf.readUtf(NetworkSecurityConstants.MAX_BEE_TYPE_KEY_LENGTH));
			if (key == null) throw new DecoderException("Invalid bee type");
			beeType = Optional.of(key);
		}
		Optional<String> directKey = buf.readBoolean()
				? Optional.of(buf.readUtf(NetworkSecurityConstants.MAX_AE_ITEM_FINGERPRINT_LENGTH)) : Optional.empty();
		return new SetAeInputFilterEntryPayload(pos, beeType, directKey, buf.readBoolean(), buf.readVarInt(),
				PacketIO.readEnum(buf, OperationType.VALUES));
	}

	public void encode(FriendlyByteBuf buf) {
		buf.writeBlockPos(pos);
		buf.writeBoolean(beeType.isPresent());
		beeType.ifPresent(v -> buf.writeUtf(v.toString(), NetworkSecurityConstants.MAX_BEE_TYPE_KEY_LENGTH));
		buf.writeBoolean(directKey.isPresent());
		directKey.ifPresent(v -> buf.writeUtf(v, NetworkSecurityConstants.MAX_AE_ITEM_FINGERPRINT_LENGTH));
		buf.writeBoolean(isBlock);
		buf.writeVarInt(slotIndex);
		buf.writeEnum(operation);
	}
}
