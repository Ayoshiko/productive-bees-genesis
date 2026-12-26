package com.ayoshiko.portSmoke;

import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNode;
import appeng.api.networking.storage.IStorageService;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.resource.ResourceAccount;
import com.ayoshiko.productivebeesgenesis.resource.ResourceHiveHost;
import com.ayoshiko.productivebeesgenesis.resource.ResourceKey;
import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeOutput;
import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeType;
import com.ayoshiko.productivebeesgenesis.resource.ResourceSideConfig;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import com.ayoshiko.productivebeesgenesis.resource.lightning.ResourceLightningIntegration;
import com.google.gson.JsonArray;
import com.moakiee.ae2lt.api.lightning.ILightningEnergyHandler;
import com.moakiee.ae2lt.blockentity.LightningCollectorBlockEntity;
import com.moakiee.ae2lt.item.BulkLightningStorageCellItem;
import com.moakiee.ae2lt.me.cell.BulkLightningCellInventory;
import com.moakiee.ae2lt.registry.ModItems;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.UUID;
import mekanism.common.lib.security.ISecurityTile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.util.LazyOptional;

import static com.moakiee.ae2lt.api.AE2LTCapabilities.LIGHTNING_ENERGY_BLOCK;
import static com.moakiee.ae2lt.api.lightning.LightningTier.EXTREME_HIGH_VOLTAGE;
import static com.moakiee.ae2lt.api.lightning.LightningTier.HIGH_VOLTAGE;

/** A real AE2LT collector and bulk cell, with only the ME grid connection supplied by the fixture. */
final class LightningPortSmoke {
    private static final BlockPos HOST = new BlockPos(7, 123, 7);
    private static final BlockPos TARGET = HOST.east();

    private LightningPortSmoke() {}

    static void verify(ServerLevel level, JsonArray checks) {
        level.getChunkAt(HOST);
        try {
            var block = com.moakiee.ae2lt.registry.ModBlocks.LIGHTNING_COLLECTOR.get().defaultBlockState();
            check(level.setBlockAndUpdate(HOST, ModBlocks.MEK_APIARY.get().defaultBlockState())
                    && level.setBlockAndUpdate(TARGET, block), "Could not place lightning fixtures");
            var host = level.getBlockEntity(HOST);
            var collector = new Collector(block);
            level.setBlockEntity(collector);
            check(host instanceof ISecurityTile && level.getBlockEntity(TARGET) == collector, "Missing lightning fixtures");
            ((ISecurityTile) host).setOwnerUUID(UUID.randomUUID());
            var state = ResourceHiveHost.ensureMechanical(host);
            check(state != null && state.reference() != null, "Lightning apiary did not bind");
            var account = state.account(host);
            var amounts = Map.of(ResourceTypes.HIGH_VOLTAGE, 137L, ResourceTypes.EXTREME_HIGH_VOLTAGE, 173L);
            var ticket = account.reserve(account.reference(), 1, new CompoundTag(), amounts);
            account.start(ticket);
            account.freeze(ticket, amounts);
            account.commit(ticket);
            state.setNativeOutput(host, ResourceNativeType.LIGHTNING, ResourceSideConfig.ALL_SIDES, false);
            var view = host.getCapability(LIGHTNING_ENERGY_BLOCK, Direction.EAST);
            var output = view.orElseThrow(IllegalStateException::new);
            check(output.getCapacity(HIGH_VOLTAGE) == state.capacity() && output.getCapacity(EXTREME_HIGH_VOLTAGE) == state.capacity()
                    && output.getStored(HIGH_VOLTAGE) == 137 && output.getStored(EXTREME_HIGH_VOLTAGE) == 173
                    && !output.canInsert(HIGH_VOLTAGE) && output.insert(EXTREME_HIGH_VOLTAGE, 7, false) == 0
                    && output.getCapacity(null) == 0 && !output.canExtract(null) && output.extract(null, 1, false) == 0
                    && output.extract(HIGH_VOLTAGE, Long.MAX_VALUE, true) == 137 && account.available().equals(amounts),
                    "Lightning output mixed voltage, accepted input or changed balances during simulation");
            state.setNativeOutput(host, ResourceNativeType.LIGHTNING, 0, false);
            check(!view.isPresent() && !host.getCapability(LIGHTNING_ENERGY_BLOCK, Direction.EAST).isPresent()
                    && ResourceNativeOutput.transfer(host, ResourceTypes.HIGH_VOLTAGE, Direction.EAST) == 0,
                    "Disabled lightning face remained available");
            state.setNativeOutput(host, ResourceNativeType.LIGHTNING, ResourceSideConfig.ALL_SIDES, false);
            check(output.extract(HIGH_VOLTAGE, 1, false) == 0 && output.getCapacity(HIGH_VOLTAGE) == 0
                    && host.getCapability(LIGHTNING_ENERGY_BLOCK, Direction.EAST).orElseThrow(IllegalStateException::new)
                            .extract(EXTREME_HIGH_VOLTAGE, 13, false) == 13, "Reopening a face revived the old lightning output");
            checks.add("AE2LT output-only voltage balances, capacity, simulated pull and face invalidation");

            var high = ResourceTypes.HIGH_VOLTAGE;
            var extreme = ResourceTypes.EXTREME_HIGH_VOLTAGE;
            var payload = high.payload();
            payload.putString("tier", "unknown");
            for (var key : new ResourceKey[]{null, ResourceTypes.FE, new ResourceKey(high.kind(), 1, payload),
                    new ResourceKey(extreme.kind(), 2, extreme.payload())}) {
                check(!ResourceLightningIntegration.canReceive(level, TARGET, Direction.WEST, key)
                        && ResourceLightningIntegration.receiver(level, TARGET, Direction.WEST, key) == null,
                        "Invalid resource fell back to a lightning tier");
            }
            var receiver = ResourceLightningIntegration.receiver(level, TARGET, Direction.WEST, high);
            check(receiver != null && receiver.simulate(-1) == 0 && receiver.execute(0) == 0
                    && receiver.simulate(Long.MAX_VALUE) == 37 && ResourceNativeOutput.canReceive(host, extreme, Direction.EAST)
                    && collector.stored(37, 23) && account.available().equals(Map.of(high, 137L, extreme, 160L)),
                    "Lightning simulation changed the real bulk cell or ledger");
            check(ResourceNativeOutput.transfer(host, high, Direction.EAST) == 37 && collector.stored(0, 23)
                    && !ResourceLightningIntegration.canReceive(level, TARGET, Direction.WEST, high)
                    && ResourceNativeOutput.transfer(host, high, Direction.EAST) == 0,
                    "AE2LT collector did not settle the remaining high-voltage capacity");
            checks.add("AE2LT rejects invalid tiers and fills a real high-voltage bulk cell through fresh collector handlers");

            collector.cached = collector.getCapability(LIGHTNING_ENERGY_BLOCK, Direction.WEST);
            var original = collector.cached;
            var handler = original.orElseThrow(IllegalStateException::new);
            var pending = ResourceLightningIntegration.receiver(level, TARGET, Direction.WEST, extreme);
            check(pending != null && pending.simulate(50) == 23, "Missing cached lightning receiver");
            collector.reissueOnInventoryRead = true;
            expectInvalid(() -> ResourceNativeOutput.transfer(host, extreme, Direction.EAST));
            expectInvalid(pending::validate);
            expectInvalid(() -> pending.simulate(1));
            expectInvalid(() -> pending.execute(1));
            check(!original.isPresent() && collector.cached.orElse(null) == handler && collector.stored(0, 23)
                    && account.available().equals(Map.of(high, 100L, extreme, 160L)) && account.transferTicket() == null
                    && account.uncertainTransfer().isEmpty(), "Retired lightning view modified storage or froze funds");
            check(ResourceNativeOutput.transfer(host, extreme, Direction.EAST) == 23 && collector.stored(0, 0)
                    && !ResourceNativeOutput.canReceive(host, extreme, Direction.EAST)
                    && account.available().equals(Map.of(high, 100L, extreme, 137L)) && account.transferTicket() == null
                    && account.uncertainTransfer().isEmpty(), "Fresh lightning view did not settle extreme voltage exactly once");
            verifyInterruptedInsert(level, account, collector, checks);
            check(level.removeBlock(TARGET, false), "Could not remove lightning collector");
            expectInvalid(receiver::validate);
            expectInvalid(() -> receiver.execute(1));
            checks.add("AE2LT invalidation during simulation, same-handler reissue, exact extreme-voltage settlement and removal");
        } finally {
            level.removeBlock(TARGET, false);
            level.removeBlock(HOST, false);
        }
    }

    private static void verifyInterruptedInsert(ServerLevel level, ResourceAccount account, Collector collector, JsonArray checks) {
        var high = ResourceTypes.HIGH_VOLTAGE;
        var extreme = ResourceTypes.EXTREME_HIGH_VOLTAGE;
        var handler = collector.cached.orElseThrow(IllegalStateException::new);
        check(handler.extract(HIGH_VOLTAGE, 7, false) == 7 && collector.stored(7, 0), "Could not reopen seven units in the cell");
        var receiver = ResourceLightningIntegration.receiver(level, TARGET, Direction.WEST, high);
        check(receiver != null && receiver.simulate(100) == 7, "Incorrect reopened lightning capacity");
        // Revoke the view inside the real insertion, after the account has removed its offer from circulation.
        collector.reissueOnInventoryRead = true;
        expectInvalid(() -> account.transfer(account.reference(), high, 7, ticket -> receiver.execute(7)));
        check(collector.stored(0, 0) && account.uncertainTransfer().equals(Map.of(high, 7L))
                && !account.canExtract(account.reference(), high) && account.canExtract(account.reference(), extreme)
                && account.available().equals(Map.of(high, 93L, extreme, 137L)), "Lost or duplicated an unconfirmed lightning insertion");
        account.resolveTransfer(account.owner(), account.transferTicket(), 7);
        check(account.transferTicket() == null && account.uncertainTransfer().isEmpty() && account.canExtract(account.reference(), high)
                && account.available().equals(Map.of(high, 93L, extreme, 137L)), "Confirmed lightning receipt was debited twice");
        checks.add("AE2LT invalidation inside a real insertion freezes only the affected tier until the receipt is confirmed");
    }

    private static final class Collector extends LightningCollectorBlockEntity {
        private final ItemStack stack = new ItemStack(ModItems.BULK_LIGHTNING_STORAGE_COMPONENT.get());
        private final IGridNode node;
        private LazyOptional<ILightningEnergyHandler> cached;
        private boolean reissueOnInventoryRead;

        Collector(BlockState state) {
            super(TARGET, state);
            BulkLightningStorageCellItem.writeStoredAmounts(stack, Long.MAX_VALUE - 37, Long.MAX_VALUE - 23);
            var cell = new BulkLightningCellInventory(stack, null);
            var service = proxy(IStorageService.class, (self, method, args) -> {
                if (!method.getName().equals("getInventory")) throw new AssertionError(method);
                if (reissueOnInventoryRead) {
                    reissueOnInventoryRead = false;
                    var handler = cached.orElseThrow(IllegalStateException::new);
                    cached.invalidate();
                    cached = LazyOptional.of(() -> handler);
                }
                return cell;
            });
            var grid = proxy(IGrid.class, (self, method, args) -> {
                if (!method.getName().equals("getStorageService")) throw new AssertionError(method);
                return service;
            });
            node = proxy(IGridNode.class, (self, method, args) -> switch (method.getName()) {
                case "isActive" -> true;
                case "getGrid" -> grid;
                default -> throw new AssertionError(method);
            });
        }

        @Override public IGridNode getActionableNode() { return node; }

        @Override
        public <T> LazyOptional<T> getCapability(Capability<T> cap, Direction side) {
            if (cap == LIGHTNING_ENERGY_BLOCK && cached != null) return cached.cast();
            return super.getCapability(cap, side);
        }

        boolean stored(long highRoom, long extremeRoom) {
            var data = BulkLightningStorageCellItem.readStoredAmounts(stack);
            return data.highVoltage() == Long.MAX_VALUE - highRoom && data.extremeHighVoltage() == Long.MAX_VALUE - extremeRoom;
        }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private static void expectInvalid(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Retired lightning receiver remained usable");
        } catch (IllegalStateException expected) {
            // Each caller checks whether the insertion had already reached the cell.
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
