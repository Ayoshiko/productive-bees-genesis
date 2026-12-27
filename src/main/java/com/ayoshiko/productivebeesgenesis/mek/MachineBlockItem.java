package com.ayoshiko.productivebeesgenesis.mek;

import mekanism.common.block.interfaces.IHasDescription;
import mekanism.common.item.block.ItemBlockTooltip;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/** Check the original inventory before vanilla consumes the block item or merges the new tile's defaults. */
public abstract class MachineBlockItem<B extends Block & IHasDescription & EntityBlock> extends ItemBlockTooltip<B> {
	protected MachineBlockItem(B block, Properties properties) {
		super(block, true, properties);
	}

	@Override
	public boolean placeBlock(BlockPlaceContext context, BlockState state) {
		ItemStack source = context.getItemInHand();
		if (!context.getLevel().isClientSide && source.getTag() != null && source.getTag().contains("BlockEntityTag")) {
			CompoundTag data = getBlockEntityData(source);
			if (data == null || !(getBlock().newBlockEntity(context.getClickedPos(), state) instanceof TileEntityMekanism tile)
					|| MachineInventoryNbt.decode(tile, data) == null) {
				if (context.getPlayer() != null) {
					context.getPlayer().displayClientMessage(Component.translatable("command.productivebeesgenesis.output.inventory"), false);
				}
				return false;
			}
		}
		return super.placeBlock(context, state);
	}

	@Override
	protected boolean updateCustomBlockEntityTag(BlockPos pos, Level level, @Nullable Player player,
			ItemStack source, BlockState state) {
		CompoundTag data = getBlockEntityData(source);
		if (data == null || data.getAllKeys().stream().noneMatch(key -> key.startsWith("productivebeesgenesis_"))) {
			return super.updateCustomBlockEntityTag(pos, level, player, source, state);
		}
		// Vanilla merges defaults from the fresh tile. Its empty Items, paid-work and redstone records
		// would shadow drop-only slots, legacy progress and old stand-alone factory tanks respectively.
		if (!(level instanceof ServerLevel) || !(level.getBlockEntity(pos) instanceof TileEntityMekanism tile)
				|| !(tile instanceof MachineInventoryNbt.Owner) || !tile.getBlockState().is(getBlock())
				|| tile.onlyOpCanSetNbt() && (player == null || !player.canUseGameMasterBlocks())) return false;
		tile.load(data.copy());
		tile.setChanged();
		return true;
	}
}
