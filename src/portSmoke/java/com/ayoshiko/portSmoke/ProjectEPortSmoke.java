package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.api.resource.ResourceHostApi;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.resource.ResourceHiveHost;
import com.ayoshiko.productivebeesgenesis.resource.ResourceOutputAccess;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import com.ayoshiko.productivebeesgenesis.resource.emc.ProjectExpansionClasses;
import com.ayoshiko.productivebeesgenesis.resource.emc.ResourceEmcPlayerOutput;
import com.google.gson.JsonArray;
import mekanism.common.lib.security.ISecurityTile;
import moze_intel.projecte.api.capabilities.PECapabilities;
import moze_intel.projecte.api.capabilities.block_entity.IEmcStorage;
import moze_intel.projecte.api.capabilities.block_entity.IEmcStorage.EmcAction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.fml.ModList;

import java.math.BigInteger;
import java.util.Map;
import java.util.UUID;

/** Only invoked when ProjectE is loaded. Uses the real Forge capability on an isolated, bound apiary. */
final class ProjectEPortSmoke {
    private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);
    private static final BigInteger LARGE = LONG_MAX.add(BigInteger.valueOf(313));

    private ProjectEPortSmoke() {}

    static void verify(ServerLevel level, BlockPos origin, JsonArray checks) throws ReflectiveOperationException {
        var pos = origin.offset(5, 8, 5);
        check(level.setBlockAndUpdate(pos, ModBlocks.MEK_APIARY.get().defaultBlockState()), "Could not place EMC apiary");
        var host = level.getBlockEntity(pos);
        check(host instanceof ISecurityTile, "Missing EMC apiary security");
        ((ISecurityTile) host).setOwnerUUID(UUID.randomUUID());
        var state = ResourceHiveHost.ensureMechanical(host);
        check(state != null && state.reference() != null, "EMC apiary did not bind");
        var account = state.account(host);
        var amounts = Map.of(ResourceTypes.EMC, LARGE);
        var ticket = account.reserve(account.reference(), 1, new CompoundTag(), amounts);
        account.start(ticket);
        account.freeze(ticket, amounts);
        account.commit(ticket);

        check(ResourceEmcPlayerOutput.state(host) == ResourceEmcPlayerOutput.State.OFFLINE,
                "Missing test owner should be offline");
        check(ResourceEmcPlayerOutput.transfer(ResourceOutputAccess.find(host), LARGE).signum() == 0
                        && account.transferTicket() == null && account.availableExact().equals(amounts),
                "Offline EMC transfer changed the account");
        checks.add("offline ProjectE recipient retains exact EMC without an outstanding transfer");

        var view = host.getCapability(PECapabilities.EMC_STORAGE_CAPABILITY, Direction.NORTH);
        var storage = view.orElseThrow(() -> new AssertionError("ProjectE EMC storage is missing"));
        check(storage.getStoredEmc() == Long.MAX_VALUE && storage.getNeededEmc() == 0
                        && storage.insertEmc(7, EmcAction.EXECUTE) == 0,
                "ProjectE storage did not expose a bounded, output-only balance");
        check(storage.extractEmc(Long.MAX_VALUE, EmcAction.SIMULATE) == Long.MAX_VALUE
                        && account.availableExact().equals(amounts), "ProjectE simulation debited EMC");
        var accepted = ResourceHostApi.transferExact(host, ResourceTypes.EMC, LARGE, offer -> {
            check(offer.amount().equals(LARGE), "Exact EMC offer was clipped to long");
            return BigInteger.valueOf(13);
        });
        check(accepted.equals(BigInteger.valueOf(13)) && storage.extractEmc(17, EmcAction.EXECUTE) == 17,
                "Partial delivery or legacy extraction failed");
        var remaining = LARGE.subtract(BigInteger.valueOf(30));
        check(remaining.equals(account.availableExact().get(ResourceTypes.EMC)), "EMC balance lost precision");
        checks.add("ProjectE output-only Forge storage, long simulation, exact partial settlement");

        if (!extractExpansion(host, storage, remaining, checks)) {
            check(storage.extractEmc(Long.MAX_VALUE, EmcAction.EXECUTE) == Long.MAX_VALUE
                            && storage.getStoredEmc() == 283 && storage.extractEmc(300, EmcAction.EXECUTE) == 283,
                    "Legacy ProjectE batches did not preserve the exact remainder");
            checks.add("standard ProjectE long extraction preserves and drains the remainder");
        }
        check(account.availableExact().isEmpty() && storage.extractEmc(1, EmcAction.EXECUTE) == 0,
                "ProjectE output was available twice");
        check(level.removeBlock(pos, false) && !view.isPresent(), "ProjectE storage was still valid after removal");
        checks.add("ProjectE storage invalidates on host removal");
    }

    private static boolean extractExpansion(BlockEntity host, IEmcStorage storage, BigInteger remaining, JsonArray checks)
            throws ReflectiveOperationException {
        if (!ModList.get().isLoaded("projectexpansion")) return false;
        var version = ModList.get().getModContainerById("projectexpansion").orElseThrow().getModInfo().getVersion();
        var formatter = ProjectExpansionClasses.find("util.EMCFormat").getMethod("formatForceShort", BigInteger.class);
        check(formatter.getReturnType() == String.class, "Unexpected Project Expansion formatter");
        Class<?> type;
        try {
            type = ProjectExpansionClasses.find("util.IEmcStorageBigInteger");
        } catch (ClassNotFoundException missing) {
            if (version.getMajorVersion() != 1 || version.getMinorVersion() != 0) throw missing;
            checks.add("Project Expansion " + version + " uses legacy ProjectE storage");
            return false;
        }
        check(type.isInstance(storage), "Project Expansion exact storage missing on the standard ProjectE view");
        var registry = ProjectExpansionClasses.find("registries.Capabilities");
        try {
            var capability = (Capability<?>) registry.getField("BIG_EMC_STORAGE_CAPABILITY").get(null);
            var exact = host.getCapability(capability, Direction.NORTH)
                    .orElseThrow(() -> new AssertionError("Project Expansion exact Forge capability missing"));
            check(exact == storage, "ProjectE and Project Expansion must share a single storage view");
        } catch (NoSuchFieldException legacy) {
            if (version.getMajorVersion() >= 2) throw legacy;
        }
        var stored = type.getMethod("getStoredEmcBigInteger");
        var extract = type.getMethod("extractEmcBigInteger", BigInteger.class, EmcAction.class);
        var insert = type.getMethod("insertEmcBigInteger", BigInteger.class, EmcAction.class);
        check(BigInteger.ZERO.equals(insert.invoke(storage, remaining, EmcAction.EXECUTE))
                        && remaining.equals(extract.invoke(storage, remaining, EmcAction.SIMULATE))
                        && remaining.equals(stored.invoke(storage)), "Project Expansion simulation or insertion changed EMC");
        check(remaining.equals(extract.invoke(storage, remaining, EmcAction.EXECUTE))
                        && BigInteger.ZERO.equals(stored.invoke(storage)), "Project Expansion exact extraction lost EMC");
        checks.add("Project Expansion " + version + " exact Forge extraction and shared ProjectE balance");
        return true;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
