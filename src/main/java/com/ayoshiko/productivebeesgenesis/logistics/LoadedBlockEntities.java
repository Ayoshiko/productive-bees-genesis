package com.ayoshiko.productivebeesgenesis.logistics;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jetbrains.annotations.Nullable;

/** 服务端物流查询不能为正在卸载的区块创建或续期临时票据。 */
public final class LoadedBlockEntities {
	private LoadedBlockEntities() {
	}

	@Nullable
	public static BlockEntity get(@Nullable Level level, BlockPos pos) {
		if (!(level instanceof ServerLevel serverLevel) || !serverLevel.getServer().isSameThread()) return null;
		var chunks = serverLevel.getChunkSource();
		int x = pos.getX() >> 4;
		int z = pos.getZ() >> 4;
		if (!chunks.hasChunk(x, z)) return null;
		var chunk = chunks.getChunkNow(x, z);
		if (chunk == null) return null;
		var tile = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
		return tile != null && !tile.isRemoved() && tile.getLevel() == level && pos.equals(tile.getBlockPos()) ? tile : null;
	}
}
