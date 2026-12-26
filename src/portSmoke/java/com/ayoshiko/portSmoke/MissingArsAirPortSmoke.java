package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.api.resource.ResourceHostApi;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.resource.ResourceAccounts;
import com.ayoshiko.productivebeesgenesis.resource.ResourceHiveHost;
import com.ayoshiko.productivebeesgenesis.resource.ResourceKey;
import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeOutput;
import com.ayoshiko.productivebeesgenesis.resource.ResourceOutputAccess;
import com.ayoshiko.productivebeesgenesis.resource.ResourceRuntime;
import com.ayoshiko.productivebeesgenesis.resource.ResourceScalarOutput;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import com.google.gson.JsonArray;
import mekanism.common.lib.security.ISecurityTile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Deliberately has no references to optional mod classes, including in method signatures. */
final class MissingArsAirPortSmoke {
    private static final BlockPos HOST = new BlockPos(86, 110, 7);

    private MissingArsAirPortSmoke() {}

    static void verify(ServerLevel level, JsonArray checks) {
        level.getChunkAt(HOST);
        check(level.setBlockAndUpdate(HOST, ModBlocks.MEK_APIARY.get().defaultBlockState()),
                "Could not place apiary for missing source and air dependencies");
        try {
            var host = level.getBlockEntity(HOST);
            check(host instanceof ISecurityTile, "Missing apiary for absent dependencies");
            ((ISecurityTile) host).setOwnerUUID(UUID.randomUUID());
            var state = ResourceHiveHost.ensureMechanical(host);
            check(state != null && state.reference() != null, "Could not bind apiary without Ars and PneumaticCraft");
            var account = state.account(host);
            var unknown = new ResourceKey(ResourceTypes.SOURCE.kind(), 7, ResourceTypes.SOURCE.payload());
            var amounts = Map.of(ResourceTypes.SOURCE, Long.MAX_VALUE, ResourceTypes.AIR, 9007199254740993L,
                    unknown, 731L, ResourceTypes.FE, 100L);
            var ticket = account.reserve(account.reference(), 1, new CompoundTag(), amounts);
            account.start(ticket);
            account.freeze(ticket, amounts);
            account.commit(ticket);
            var store = ResourceRuntime.accounts(level.getServer()).accounts();
            var before = store.save();
            var access = ResourceOutputAccess.find(host);
            check(access != null && access.sourceCapability() == null, "Missing Ars exposed a source capability");
            for (var key : List.of(ResourceTypes.SOURCE, ResourceTypes.AIR, unknown)) {
                check(!ResourceTypes.available(key) && !ResourceNativeOutput.canReceive(host, key, Direction.EAST)
                                && ResourceNativeOutput.transfer(host, key, Direction.EAST) == 0,
                        "Disabled resource reached native output for " + key);
                check(ResourceHostApi.transfer(host, key, Long.MAX_VALUE, offer -> {
                    throw new AssertionError("Disabled resource reached a receiver for " + key);
                }) == 0, "Missing dependency authorized transfer for " + key);
                check(ResourceHostApi.transferExact(host, key, BigInteger.ONE, offer -> {
                    throw new AssertionError("Disabled resource reached an exact receiver for " + key);
                }).signum() == 0, "Missing dependency authorized exact transfer for " + key);
                if (key.equals(unknown)) continue;
                var scalar = new ResourceScalarOutput(access, key);
                check(!scalar.canExtract() && scalar.stored() == 0 && scalar.capacity() == 0
                                && scalar.extract(Long.MAX_VALUE, true) == 0 && scalar.extract(Long.MAX_VALUE, false) == 0,
                        "Missing dependency leaked a balance for " + key);
            }
            check(before.equals(store.save()) && account.available().equals(amounts) && account.transferTicket() == null,
                    "Missing dependencies changed the stored ledger");
            check(ResourceHostApi.transfer(host, ResourceTypes.FE, 100, offer -> 13) == 13,
                    "Missing source or air dependency blocked independent FE output");
            var restored = ResourceAccounts.load(store.save(), () -> {}).find(account.reference().sourceId());
            check(restored != null && restored.available().equals(Map.of(ResourceTypes.SOURCE, Long.MAX_VALUE,
                            ResourceTypes.AIR, 9007199254740993L, unknown, 731L, ResourceTypes.FE, 87L)),
                    "Source, air or unknown balances changed on reload");
            checks.add("Absent Ars and PneumaticCraft block native and API extraction, preserve raw balances across NBT reload and allow FE");
        } finally {
            level.removeBlock(HOST, false);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
