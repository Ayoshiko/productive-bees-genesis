package com.ayoshiko.productivebeesgenesis.network;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;

/** Client-thread state lives only for the current level and the active play connection. */
@Mod.EventBusSubscriber(modid = ProductiveBeesGenesis.MOD_ID, value = Dist.CLIENT)
public final class ForgeClientPacketContext {
    static final Ae2FilterSyncPart.Receiver FILTER_PARTS = new Ae2FilterSyncPart.Receiver();

    private ForgeClientPacketContext() {}

    @SubscribeEvent
    public static void unload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide()) FILTER_PARTS.reset();
    }

    @Nullable
    static Player player(Connection connection) {
        var minecraft = Minecraft.getInstance();
        var active = minecraft.getConnection();
        return active != null && active.getConnection() == connection ? minecraft.player : null;
    }
}
