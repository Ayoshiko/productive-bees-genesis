package com.ayoshiko.portClientSmoke;

import appeng.api.stacks.AEItemKey;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2InputFilter;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2ItemFingerprint;
import com.ayoshiko.productivebeesgenesis.network.NetworkSecurityConstants;
import mekanism.common.inventory.container.tile.MekanismTileContainer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;

import static com.ayoshiko.portClientSmoke.PortFilterMultiplayerSmoke.check;

/** The server creates one machine. Each client reconstructs expected keys locally without importing server data. */
final class PortFilterFixture {
    static final BlockPos POS = new BlockPos(8, 65, 8);
    static final int ROWS = 128;
    static final int LAST = 1023;
    static final int NEW_SLOT = 5;
    static final long HOST_AMOUNT = 731;
    static final long VIEWER_AMOUNT = 802;
    static final String ADDRESS = "127.0.0.1";
    private static final long GLOBAL_RESERVE = 8_000_000_000_000_000_001L;
    private static final String TAG = "蜜".repeat(3850);

    static int prepare(MinecraftServer server, String world) {
        check(server.isSameThread() && world.equals(server.getWorldData().getLevelName())
                && server.getWorldData().isFlatWorld() && server.getPlayerCount() == 1,
                "Refused to use a non-fixture world");
        var level = server.overworld();
        ServerPlayer host = server.getPlayerList().getPlayerByName(PortFilterPeer.HOST);
        check(host != null && host.level() == level && host.connection.connection.isMemoryConnection(), "Expected local host");
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        for (var block : BlockPos.betweenClosed(POS.offset(-3, -1, -3), POS.offset(3, -1, 3))) {
            level.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
        }
        check(level.setBlockAndUpdate(POS, ModBlocks.MEK_CENTRIFUGE.get().defaultBlockState()), "Machine placement failed");
        var machine = machine(server);
        machine.productivebeesgenesis$getAe2StateHolder().setSmeltingCompatEnabled(false);
        check(!machine.productivebeesgenesis$canProcessInput(new ItemStack(Items.COBBLESTONE)), "Expected disabled smelting");
        var filter = machine.productivebeesgenesis$getAeInputFilter();
        check(filter != null && filter.getNonEmptyEntries().isEmpty(), "Expected a new empty machine");
        filter.setFilterMode(Ae2InputFilter.FilterMode.WHITELIST);
        filter.setPreciseMode(true);
        filter.setGlobalReserveAmount(GLOBAL_RESERVE);
        filter.setGlobalNetworkStock(true);
        if (!filter.isUnlimitedAllFallback()) filter.toggleUnlimitedAllFallback();
        host.teleportTo(level, 8.5, POS.getY(), 6.5, 0, 25);
        try {
            var loopback = InetAddress.getByName(ADDRESS);
            int port;
            try (ServerSocket socket = new ServerSocket(0, 1, loopback)) {
                port = socket.getLocalPort();
            }
            // Do not use publishServer: the fixture must not listen on the LAN or advertise itself.
            server.setUsesAuthentication(false);
            server.getConnection().startTcpServerListener(loopback, port);
            return port;
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    static void positionViewer(MinecraftServer server) {
        var viewer = server.getPlayerList().getPlayerByName(PortFilterPeer.VIEWER);
        var host = server.getPlayerList().getPlayerByName(PortFilterPeer.HOST);
        check(server.getPlayerCount() == 2 && viewer != null && host != null && !host.getUUID().equals(viewer.getUUID())
                && !viewer.connection.connection.isMemoryConnection()
                && viewer.connection.connection.getRemoteAddress() instanceof InetSocketAddress address
                && address.getAddress().isLoopbackAddress(), "Expected two distinct local players with a TCP viewer");
        viewer.teleportTo(server.overworld(), 8.5, POS.getY(), 10.5, 180, 25);
        // The TCP client can acknowledge the 125-block jump before the next server tick.
        // Start vanilla's per-tick movement check at the new location, as on respawn.
        viewer.connection.resetPosition();
    }

    private static TileEntityMekCentrifuge machine(MinecraftServer server) {
        check(server.isSameThread(), "Server access outside the server thread");
        return (TileEntityMekCentrifuge) server.overworld().getBlockEntity(POS);
    }

    private static Ae2InputFilter sharedFilter(MinecraftServer server) {
        var machine = machine(server);
        check(server.getPlayerCount() == 2, "Missing viewer");
        for (var player : server.getPlayerList().getPlayers()) {
            check(player.containerMenu instanceof MekanismTileContainer<?> container && container.getTileEntity() == machine
                    && container.stillValid(player), "Both players must hold real menus for the same machine");
        }
        return machine.productivebeesgenesis$getAeInputFilter();
    }

    static void fill(MinecraftServer server) {
        var filter = sharedFilter(server);
        check(filter.getNonEmptyEntries().isEmpty() && Ae2InputFilter.getMaxDirectAmount() >= VIEWER_AMOUNT,
                "Unexpected initial filter state or configured pull limit");
        for (int row = 0; row < ROWS; row++) {
            int slot = slot(row);
            AEItemKey key = key(row);
            var fingerprint = Ae2ItemFingerprint.encodeBounded(key, server.registryAccess(),
                    NetworkSecurityConstants.MAX_AE_ITEM_FINGERPRINT_LENGTH);
            check(fingerprint != null, "Oversized test key at " + row);
            filter.setDirectEntryFingerprintAt(slot, fingerprint);
            filter.resolveDirectKey(slot, key);
            filter.setDirectAmountAt(slot, row + 1L);
            filter.setDirectReserveAmountAt(slot, Long.MAX_VALUE - row);
            if (row % 2 == 0) filter.toggleDirectUnlimitedAt(slot);
            if (row % 3 == 0) filter.toggleDirectNetworkStockAt(slot);
        }
        verifyLarge(filter, server.registryAccess(), false, false);
        machine(server).markForSave();
    }

    private static int slot(int row) {
        return row == ROWS - 1 ? LAST : 2 * row;
    }

    private static AEItemKey key(int row) {
        var stack = new ItemStack(Items.COBBLESTONE);
        stack.getOrCreateTag().putInt("row", row);
        stack.getOrCreateTag().putString("label", TAG);
        return AEItemKey.of(stack);
    }

    static boolean hasSettings(Ae2InputFilter filter) {
        return filter.getFilterMode() == Ae2InputFilter.FilterMode.WHITELIST && filter.isPreciseMode()
                && filter.isGlobalNetworkStock() && filter.getGlobalReserveAmount() == GLOBAL_RESERVE
                && filter.isUnlimitedAllFallback();
    }

    static void verifyLarge(Ae2InputFilter filter, HolderLookup.Provider access, boolean edited, boolean client) {
        var entries = filter.getNonEmptyEntries();
        check(hasSettings(filter) && entries.size() == ROWS && filter.getCapacity() == LAST + 1,
                "Missing complete fixed-position snapshot");
        for (int row = 0; row < ROWS; row++) {
            int slot = slot(row);
            long expected = edited && slot == 0 ? HOST_AMOUNT : edited && slot == LAST ? VIEWER_AMOUNT : row + 1L;
            var fingerprint = Ae2ItemFingerprint.encode(key(row), access);
            check(entries.get(row).index() == slot && filter.isDirectEntry(slot)
                    && fingerprint.equals(filter.getEntryAt(slot).directFingerprint)
                    && filter.getDirectAmountAt(slot) == expected && filter.getDirectReserveAmountAt(slot) == Long.MAX_VALUE - row
                    && filter.getDirectVisibleAmountAt(slot) == 0L && filter.isDirectUnlimitedAt(slot) == (row % 2 == 0)
                    && filter.isDirectNetworkStockAt(slot) == (row % 3 == 0)
                    && (!client || !filter.isDirectProcessableAt(slot)), "Mismatched row " + row + " at slot " + slot);
        }
    }

    static void verifyEdits(MinecraftServer server) {
        verifyLarge(sharedFilter(server), server.registryAccess(), true, false);
    }

    static void verifyNewEntry(Ae2InputFilter filter, HolderLookup.Provider access) {
        String fingerprint = Ae2ItemFingerprint.encode(AEItemKey.of(Items.COBBLESTONE), access);
        check(hasSettings(filter) && filter.getNonEmptyEntries().size() == 1 && filter.isDirectEntry(NEW_SLOT)
                && fingerprint.equals(filter.getEntryAt(NEW_SLOT).directFingerprint)
                && filter.getDirectAmountAt(NEW_SLOT) == Ae2InputFilter.DEFAULT_DIRECT_AMOUNT
                && filter.getDirectReserveAmountAt(NEW_SLOT) == 0 && !filter.isDirectUnlimitedAt(NEW_SLOT)
                && !filter.isDirectNetworkStockAt(NEW_SLOT), "First entry after clear did not synchronize");
    }

    static void verifyNewEntry(MinecraftServer server) {
        verifyNewEntry(sharedFilter(server), server.registryAccess());
    }
}
