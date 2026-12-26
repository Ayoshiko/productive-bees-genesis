package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.resource.ResourceHiveHost;
import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeOutput;
import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeType;
import com.ayoshiko.productivebeesgenesis.resource.ResourceSideConfig;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import com.ayoshiko.productivebeesgenesis.resource.souls.ResourceSoulIntegration;
import com.google.gson.JsonArray;
import mekanism.common.lib.security.ISecurityTile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;

import java.util.Map;
import java.util.UUID;

/** Real Forge Souls blocks. Titanium queues new network members until the next network tick. */
final class SoulPortSmoke {
    private static final BlockPos HOST = new BlockPos(7, 119, 8);
    private static final BlockPos DIRECT = HOST.west();
    private static final BlockPos PIPE = HOST.east();
    // SoulLaserBaseBlock.canConnect accepts only the upper face on Forge 1.0.9.
    private static final BlockPos REMOTE = PIPE.below();

    private SoulPortSmoke() {}

    static void prepare(ServerLevel level) {
        var base = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("industrialforegoingsouls:soul_laser_base")).orElseThrow();
        var pipe = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("industrialforegoingsouls:soul_network_pipe")).orElseThrow();
        check(level.setBlockAndUpdate(HOST, ModBlocks.MEK_APIARY.get().defaultBlockState())
                        && level.setBlockAndUpdate(DIRECT, base.defaultBlockState())
                        && level.setBlockAndUpdate(REMOTE, base.defaultBlockState())
                        && level.setBlockAndUpdate(PIPE, pipe.defaultBlockState()), "Could not place soul fixtures");
    }

    static void verify(ServerLevel level, JsonArray checks) throws ReflectiveOperationException {
        var host = level.getBlockEntity(HOST);
        check(host instanceof ISecurityTile, "Missing soul apiary");
        ((ISecurityTile) host).setOwnerUUID(UUID.randomUUID());
        var state = ResourceHiveHost.ensureMechanical(host);
        check(state != null && state.reference() != null, "Soul apiary did not bind");
        int capacity = Class.forName("com.buuz135.industrialforegoingsouls.config.ConfigSoulLaserBase")
                .getField("SOUL_STORAGE_AMOUNT").getInt(null);
        check(capacity > 0 && stored(level, DIRECT) == 0 && stored(level, REMOTE) == 0, "Unexpected initial soul storage");
        var account = state.account(host);
        var amounts = Map.of(ResourceTypes.SOUL, 2L * capacity);
        var ticket = account.reserve(account.reference(), 1, new CompoundTag(), amounts);
        account.start(ticket);
        account.freeze(ticket, amounts);
        account.commit(ticket);

        state.setNativeOutput(host, ResourceNativeType.SOUL, 0, false);
        check(!ResourceNativeOutput.canReceive(host, ResourceTypes.SOUL, Direction.WEST)
                        && ResourceNativeOutput.transfer(host, ResourceTypes.SOUL, Direction.EAST) == 0,
                "Disabled face leaked souls");
        state.setNativeOutput(host, ResourceNativeType.SOUL, ResourceSideConfig.ALL_SIDES, false);
        var direct = ResourceSoulIntegration.receiver(level, DIRECT);
        var network = ResourceSoulIntegration.receiver(level, PIPE);
        check(direct != null && direct.simulate(Long.MAX_VALUE) == capacity, "Direct laser base did not offer its capacity");
        check(network != null && network.simulate(Long.MAX_VALUE) == capacity, "Pipe did not find the laser base below it");
        check(account.available().equals(amounts)
                        && stored(level, DIRECT) == 0 && stored(level, REMOTE) == 0,
                "Soul simulation changed storage");
        check(ResourceNativeOutput.transfer(host, ResourceTypes.SOUL, Direction.WEST) == capacity
                        && stored(level, DIRECT) == capacity && stored(level, REMOTE) == 0
                        && direct.execute(1) == 0 && !ResourceNativeOutput.canReceive(host, ResourceTypes.SOUL, Direction.WEST)
                        && account.available().equals(Map.of(ResourceTypes.SOUL, (long) capacity)),
                "Direct soul delivery did not respect remaining capacity");
        check(ResourceNativeOutput.transfer(host, ResourceTypes.SOUL, Direction.EAST) == capacity
                        && stored(level, REMOTE) == capacity && account.available().isEmpty()
                        && account.transferTicket() == null && ResourceSoulIntegration.receiver(level, PIPE) == null,
                "Soul pipe did not settle exactly once at the remote laser base");
        checks.add("Industrial Foregoing Souls direct and pipe delivery, face restrictions, simulation and capacity");

        check(level.removeBlock(PIPE, false), "Failed to remove soul pipe");
        try {
            network.validate();
            throw new AssertionError("Removed soul network remained usable");
        } catch (IllegalStateException expected) {
            checks.add("Industrial Foregoing Souls rejects a detached network receiver");
        }
        level.removeBlock(REMOTE, false);
        level.removeBlock(DIRECT, false);
        level.removeBlock(HOST, false);
    }

    private static int stored(ServerLevel level, BlockPos pos) throws ReflectiveOperationException {
        var base = level.getBlockEntity(pos);
        check(base != null, "Missing soul laser base at " + pos);
        return (int) base.getClass().getMethod("getSoulAmount").invoke(base);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
