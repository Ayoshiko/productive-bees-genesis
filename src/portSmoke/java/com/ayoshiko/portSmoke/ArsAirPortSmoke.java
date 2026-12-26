package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.resource.ResourceAirTransfer;
import com.ayoshiko.productivebeesgenesis.resource.ResourceHiveHost;
import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeOutput;
import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeType;
import com.ayoshiko.productivebeesgenesis.resource.ResourceOutputAccess;
import com.ayoshiko.productivebeesgenesis.resource.ResourceSideConfig;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import com.ayoshiko.productivebeesgenesis.resource.air.ResourceAirOutput;
import com.ayoshiko.productivebeesgenesis.resource.ars.ResourceArsIntegration;
import com.google.gson.JsonArray;
import com.hollingsworth.arsnouveau.api.source.ISourceTile;
import me.desht.pneumaticcraft.api.PNCCapabilities;
import me.desht.pneumaticcraft.common.block.entity.PressureTubeBlockEntity;
import mekanism.api.RelativeSide;
import mekanism.common.lib.security.ISecurityTile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.Map;
import java.util.UUID;

/** Synchronous checks with Forge Ars Nouveau and PneumaticCraft installed together. */
final class ArsAirPortSmoke {
    private static final BlockPos HOST = new BlockPos(86, 110, 7);
    private static final BlockPos JAR = HOST.west();
    private static final BlockPos TUBE = HOST.east();
    private static final BlockPos OTHER_TUBE = HOST.north();

    private ArsAirPortSmoke() {}

    static void verify(ServerLevel level, JsonArray checks) {
        var jar = ForgeRegistries.BLOCKS.getDelegateOrThrow(ResourceLocation.parse("ars_nouveau:source_jar")).value();
        var tube = ForgeRegistries.BLOCKS.getDelegateOrThrow(ResourceLocation.parse("pneumaticcraft:pressure_tube")).value();
        level.getChunkAt(HOST);
        try {
            check(level.setBlockAndUpdate(HOST, ModBlocks.MEK_APIARY.get().defaultBlockState())
                            && level.setBlockAndUpdate(JAR, jar.defaultBlockState())
                            && level.setBlockAndUpdate(TUBE, tube.defaultBlockState()), "Could not place Ars and air fixtures");
            var host = level.getBlockEntity(HOST);
            check(host instanceof ISecurityTile && host instanceof ISourceTile, "Missing Ars apiary mixin");
            ((ISecurityTile) host).setOwnerUUID(UUID.randomUUID());
            var state = ResourceHiveHost.ensureMechanical(host);
            check(state != null && state.reference() != null, "Ars and air apiary did not bind");
            var account = state.account(host);
            var amounts = Map.of(ResourceTypes.SOURCE, 137L, ResourceTypes.AIR, 173L);
            var ticket = account.reserve(account.reference(), 1, new CompoundTag(), amounts);
            account.start(ticket);
            account.freeze(ticket, amounts);
            account.commit(ticket);
            state.setNativeOutput(host, ResourceNativeType.SOURCE, 0, false);
            state.setNativeOutput(host, ResourceNativeType.AIR, 0, true);
            check(!ResourceNativeOutput.canReceive(host, ResourceTypes.SOURCE, Direction.WEST)
                            && ResourceNativeOutput.transfer(host, ResourceTypes.SOURCE, Direction.WEST) == 0
                            && ((ISourceTile) host).removeSource(1) == 0
                            && !ResourceNativeOutput.canReceive(host, ResourceTypes.AIR, Direction.EAST)
                            && ResourceNativeOutput.transfer(host, ResourceTypes.AIR, Direction.EAST) == 0
                            && account.available().equals(amounts), "Disabled faces leaked source or air");
            verifySource(level, host, state, checks);
            verifyAir(level, host, state, checks);
            verifyAutoAir(level, host, state, checks);
            check(account.available().equals(Map.of(ResourceTypes.SOURCE, 87L, ResourceTypes.AIR, 81L))
                            && account.transferTicket() == null && account.uncertainTransfer().isEmpty(),
                    "Ars and air transfers did not settle independently");
        } finally {
            level.removeBlock(OTHER_TUBE, false);
            level.removeBlock(TUBE, false);
            level.removeBlock(JAR, false);
            level.removeBlock(HOST, false);
        }
    }

    private static void verifySource(ServerLevel level, BlockEntity host, ResourceHiveHost state, JsonArray checks) {
        var source = (ISourceTile) host;
        var account = state.account(host);
        var target = level.getBlockEntity(JAR);
        check(target instanceof ISourceTile, "Missing Ars source jar");
        var jar = (ISourceTile) target;
        int capacity = jar.getMaxSource();
        jar.setSource(capacity - 37);
        state.setNativeOutput(host, ResourceNativeType.SOURCE, ResourceSideConfig.ALL_SIDES, false);
        var receiver = ResourceArsIntegration.receiver(level, JAR, Direction.EAST);
        check(receiver != null && receiver.simulate(-1) == 0 && receiver.simulate(Long.MAX_VALUE) == 37
                        && ResourceArsIntegration.canReceive(level, JAR, Direction.EAST)
                        && ResourceNativeOutput.canReceive(host, ResourceTypes.SOURCE, Direction.WEST)
                        && jar.getSource() == capacity - 37 && source.getSource() == 137,
                "Ars source simulation modified the jar or the ledger");
        check(ResourceNativeOutput.transfer(host, ResourceTypes.SOURCE, Direction.WEST) == 37
                        && jar.getSource() == capacity && !jar.canAcceptSource()
                        && target.saveWithoutMetadata().getInt("source") == capacity
                        && !ResourceNativeOutput.canReceive(host, ResourceTypes.SOURCE, Direction.WEST)
                        && ResourceNativeOutput.transfer(host, ResourceTypes.SOURCE, Direction.WEST) == 0
                        && account.transferTicket() == null && account.canExtract(account.reference(), ResourceTypes.SOURCE)
                        && source.getSource() == 100, "Filling an Ars jar left an unsettled transfer");
        receiver.validate();
        int limit = source.getMaxSource();
        source.setMaxSource(0);
        check(!source.canAcceptSource() && source.getMaxSource() == limit && source.getTransferRate() > 0
                        && source.addSource(5) == 100 && source.setSource(0) == 100
                        && source.removeSource(13) == 87 && source.removeSource(-1) == 87 && source.removeSource(0) == 87
                        && account.available().get(ResourceTypes.SOURCE) == 87,
                "ISourceTile setters or withdrawal returned an incorrect balance");
        checks.add("Ars jar capacity, face restrictions, exact full-jar settlement and read-only ISourceTile balances");
        jar.removeSource(1);
        check(receiver.simulate(1) == 1, "Jar failed to reopen after extraction");
        replace(level, target, receiver);
        check(jar.getSource() == capacity - 1 && ((ISourceTile) level.getBlockEntity(JAR)).getSource() == 0,
                "A stale Ars receiver mutated the old or replacement jar");
        checks.add("Ars jar replacement invalidates pending receivers");
    }

    private static void verifyAir(ServerLevel level, BlockEntity host, ResourceHiveHost state, JsonArray checks) {
        var target = level.getBlockEntity(TUBE);
        check(target instanceof PressureTubeBlockEntity, "Missing PneumaticCraft pressure tube");
        var cap = PNCCapabilities.AIR_HANDLER_MACHINE_CAPABILITY;
        var tube = target.getCapability(cap, Direction.WEST).orElseThrow(IllegalStateException::new);
        check(tube.getAir() == 0 && !host.getCapability(cap, Direction.EAST).isPresent(),
                "Unexpected initial tube balance or writable apiary air storage");
        int ceiling = ResourceAirTransfer.room(0, tube.getVolume(), tube.getDangerPressure(), tube.getCriticalPressure());
        check(ceiling > 73, "Unexpected tube pressure limits");
        var receiver = ResourceAirOutput.receiver(level, TUBE, Direction.WEST);
        check(receiver != null && receiver.simulate(-1) == 0, "Missing pressure tube receiver");
        tube.setVolumeUpgrades(1);
        long expanded = receiver.simulate(Long.MAX_VALUE);
        tube.setVolumeUpgrades(0);
        check(expanded > ceiling && receiver.execute(expanded) == 0 && tube.getAir() == 0,
                "Air delivery exceeded the reduced tube capacity");
        tube.addAir(-1);
        check(receiver.simulate(Long.MAX_VALUE) == ceiling + 1L && tube.getAir() == -1,
                "Vacuum air simulation used the wrong units");
        tube.addAir(ceiling - 72);
        state.setNativeOutput(host, ResourceNativeType.AIR, ResourceSideConfig.ALL_SIDES, true);
        var account = state.account(host);
        check(receiver.simulate(Long.MAX_VALUE) == 73 && ResourceAirOutput.canReceive(level, TUBE, Direction.WEST)
                        && ResourceNativeOutput.canReceive(host, ResourceTypes.AIR, Direction.EAST)
                        && tube.getAir() == ceiling - 73 && account.available().get(ResourceTypes.AIR) == 173,
                "Air simulation modified the tube or the ledger");
        check(ResourceNativeOutput.transfer(host, ResourceTypes.AIR, Direction.EAST) == 73 && tube.getAir() == ceiling
                        && tube.getPressure() < Math.min(tube.getDangerPressure(), tube.getCriticalPressure())
                        && target.saveWithoutMetadata().getCompound("AirHandler").getInt("Air") == ceiling
                        && !ResourceNativeOutput.canReceive(host, ResourceTypes.AIR, Direction.EAST)
                        && ResourceNativeOutput.transfer(host, ResourceTypes.AIR, Direction.EAST) == 0
                        && account.transferTicket() == null && account.canExtract(account.reference(), ResourceTypes.AIR)
                        && account.available().get(ResourceTypes.AIR) == 100, "Native air delivery crossed a safety limit");
        checks.add("PneumaticCraft vacuum, volume downgrade, face restrictions, exact pressure-limited delivery and NBT");
        tube.addAir(-1);
        check(receiver.simulate(1) == 1, "Pressure tube failed to reopen after extraction");
        var pipe = (PressureTubeBlockEntity) target;
        pipe.setSideClosed(Direction.WEST, true);
        check(!ResourceAirOutput.canReceive(level, TUBE, Direction.WEST)
                        && ResourceAirOutput.canReceive(level, TUBE, Direction.EAST)
                        && !ResourceNativeOutput.canReceive(host, ResourceTypes.AIR, Direction.EAST)
                        && ResourceNativeOutput.transfer(host, ResourceTypes.AIR, Direction.EAST) == 0,
                "The closed tube face accepted air or blocked an unrelated face");
        assertInvalid(receiver, TUBE);
        check(tube.getAir() == ceiling - 1 && account.available().get(ResourceTypes.AIR) == 100,
                "Closing a tube face allowed an old receiver to deliver air");
        pipe.setSideClosed(Direction.WEST, false);
        receiver = ResourceAirOutput.receiver(level, TUBE, Direction.WEST);
        check(receiver != null && receiver.simulate(1) == 1, "Reopened tube face did not accept air");
        checks.add("PneumaticCraft face closure invalidates a pending receiver without replacing the tube");
        replace(level, target, receiver);
        var replacement = level.getBlockEntity(TUBE).getCapability(cap, Direction.WEST).orElseThrow(IllegalStateException::new);
        check(tube.getAir() == ceiling - 1 && replacement.getAir() == 0,
                "A stale air receiver mutated the old or replacement pressure tube");
        checks.add("PneumaticCraft tube replacement invalidates pending receivers");
    }

    private static void verifyAutoAir(ServerLevel level, BlockEntity host, ResourceHiveHost state, JsonArray checks) {
        var block = level.getBlockState(TUBE).getBlock();
        check(level.setBlockAndUpdate(OTHER_TUBE, block.defaultBlockState()), "Could not place second pressure tube");
        var cap = PNCCapabilities.AIR_HANDLER_MACHINE_CAPABILITY;
        var selected = level.getBlockEntity(TUBE).getCapability(cap, Direction.WEST).orElseThrow(IllegalStateException::new);
        var other = level.getBlockEntity(OTHER_TUBE).getCapability(cap, Direction.SOUTH).orElseThrow(IllegalStateException::new);
        int limit = ResourceAirTransfer.room(0, selected.getVolume(), selected.getDangerPressure(), selected.getCriticalPressure());
        selected.addAir(limit - 19);
        var account = state.account(host);
        int east = 1 << RelativeSide.fromDirections(ResourceSideConfig.facing(host), Direction.EAST).ordinal();
        var worker = new ResourceAirOutput(ResourceOutputAccess.find(host));
        try {
            state.setNativeOutput(host, ResourceNativeType.AIR, east, false);
            worker.tick();
            check(selected.getAir() == limit - 19 && other.getAir() == 0 && account.available().get(ResourceTypes.AIR) == 100,
                    "Disabled automatic output moved air");
            state.setNativeOutput(host, ResourceNativeType.AIR, east, true);
            check(!ResourceNativeOutput.canReceive(host, ResourceTypes.AIR, Direction.NORTH)
                            && ResourceNativeOutput.canReceive(host, ResourceTypes.AIR, Direction.EAST),
                    "Single-face air configuration did not follow host orientation");
            worker.tick();
            check(selected.getAir() == limit && other.getAir() == 0 && account.available().get(ResourceTypes.AIR) == 81,
                    "Automatic output failed to settle against the selected tube only");
            selected.addAir(-11);
            worker.tick();
            check(selected.getAir() == limit - 11 && other.getAir() == 0 && account.available().get(ResourceTypes.AIR) == 81,
                    "Repeated automatic output in one tick debited the ledger twice");
        } finally {
            worker.invalidate();
        }
        worker.changed();
        worker.tick();
        check(selected.getAir() == limit - 11 && other.getAir() == 0, "Invalidated air worker delivered air");
        checks.add("PneumaticCraft automatic output obeys the selected face, eject switch, same-tick limit and invalidation");
    }

    private static void replace(ServerLevel level, BlockEntity target, ResourceNativeOutput.Receiver receiver) {
        var pos = target.getBlockPos();
        var block = target.getBlockState().getBlock();
        check(level.removeBlock(pos, false) && level.setBlockAndUpdate(pos, block.defaultBlockState())
                        && level.getBlockEntity(pos) != target, "Could not replace receiver at " + pos);
        assertInvalid(receiver, pos);
    }

    private static void assertInvalid(ResourceNativeOutput.Receiver receiver, BlockPos pos) {
        try {
            receiver.validate();
            throw new AssertionError("Detached receiver remained valid at " + pos);
        } catch (IllegalStateException expected) {
            // An old receipt must not refer to a different block at the same position.
        }
        try {
            receiver.execute(1);
            throw new AssertionError("Detached receiver accepted a call at " + pos);
        } catch (IllegalStateException expected) {
            // Direct execution must also verify identity before invoking the old receiver.
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
