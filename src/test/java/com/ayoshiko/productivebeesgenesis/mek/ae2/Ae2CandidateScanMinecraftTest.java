package com.ayoshiko.productivebeesgenesis.mek.ae2;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.networking.storage.IStorageService;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.MEStorage;
import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.ayoshiko.productivebeesgenesis.util.PbDataComponents;
import cy.jdkdigital.productivebees.init.ModItems;
import mekanism.api.Action;
import mekanism.api.inventory.IInventorySlot;
import mekanism.common.inventory.slot.BasicInventorySlot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@Tag("minecraft")
class Ae2CandidateScanMinecraftTest {
    @AfterEach
    void releaseSharedState() {
        Ae2NetworkCandidateDirectory.clearAll();
        Ae2NetworkWorkCoordinator.clearAll();
    }

    @Test
    void preciseWhitelistUsesConfiguredCompleteKeyWithoutEnumeratingTheNetwork() {
        var fixture = new Fixture();
        var configured = namedComb("configured");
        fixture.filter.setFilterMode(Ae2InputFilter.FilterMode.WHITELIST);
        fixture.filter.setPreciseMode(true);
        fixture.holder.setAeInputNbtIgnore(false);
        fixture.direct(configured, 7);
        var selected = fixture.collect(100);
        assertEquals(1, selected.size());
        assertEquals(configured, selected.getFirst().key);
        assertEquals(7, selected.getFirst().remaining);
        assertTrue(selected.getFirst().marked);
        assertFalse(selected.getFirst().smelting);
        assertFalse(selected.getFirst().resourceDeferred);
        assertEquals(-1, selected.getFirst().reserveFloor);
        verifyNoInteractions(fixture.service, fixture.storage);
    }

    @Test
    void unresolvedDirectEntryRetriesAfterInventoryAppearsThenUsesResolvedKey() {
        var fixture = new Fixture();
        var configured = namedComb("restored");
        fixture.filter.setFilterMode(Ae2InputFilter.FilterMode.WHITELIST);
        fixture.filter.setPreciseMode(true);
        fixture.holder.setAeInputNbtIgnore(false);
        fixture.filter.setDirectEntryFingerprintAt(0, configured.toString());
        fixture.filter.setDirectAmountAt(0, 7);
        when(fixture.service.getCachedInventory()).thenReturn(fixture.inventory);

        assertTrue(fixture.collect(100).isEmpty());

        fixture.inventory.add(configured, 1);
        when(fixture.level.getGameTime()).thenReturn(101L);
        var selected = fixture.collect(101);
        assertEquals(1, selected.size());
        assertEquals(configured, selected.getFirst().key);
        assertEquals(7, selected.getFirst().remaining);
        assertEquals(configured, fixture.filter.getDirectEntries().getFirst().key());

        clearInvocations(fixture.service, fixture.storage);
        when(fixture.level.getGameTime()).thenReturn(102L);
        var repeated = fixture.collect(102);
        assertEquals(1, repeated.size());
        assertEquals(configured, repeated.getFirst().key);
        verifyNoInteractions(fixture.service, fixture.storage);
    }

    @Test
    void resolvedDirectEntriesKeepAmountsAndResolveReplacementFingerprints() {
        var fixture = new Fixture();
        var first = namedComb("first");
        var replacement = namedComb("replacement");
        var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        fixture.filter.setFilterMode(Ae2InputFilter.FilterMode.WHITELIST);
        fixture.filter.setPreciseMode(true);
        fixture.holder.setAeInputNbtIgnore(false);
        fixture.filter.setDirectEntryFingerprintAt(0, Ae2ItemFingerprint.encode(first, registries));
        fixture.filter.setDirectAmountAt(0, 7);
        when(fixture.service.getCachedInventory()).thenReturn(fixture.inventory);

        var initial = fixture.collect(100);
        assertEquals(first, initial.getFirst().key);
        assertEquals(7, initial.getFirst().remaining);
        assertEquals(first, fixture.filter.getResolvedDirectKey(0));

        fixture.filter.setDirectAmountAt(0, 9);
        var resolved = fixture.collect(101);
        assertEquals(1, resolved.size());
        assertEquals(first, resolved.getFirst().key);
        assertEquals(9, resolved.getFirst().remaining);

        fixture.filter.setDirectEntryFingerprintAt(0, Ae2ItemFingerprint.encode(replacement, registries));
        fixture.filter.setDirectAmountAt(0, 11);
        var replaced = fixture.collect(102);
        assertEquals(1, replaced.size());
        assertEquals(replacement, replaced.getFirst().key);
        assertEquals(11, replaced.getFirst().remaining);
        assertEquals(replacement, fixture.filter.getResolvedDirectKey(0));
    }

    @Test
    void mixedDirectAndDirectoryPathsDeduplicateWithoutLosingComponentVariants() {
        var fixture = new Fixture();
        var first = namedComb("first");
        var second = namedComb("second");
        fixture.filter.setFilterMode(Ae2InputFilter.FilterMode.WHITELIST);
        fixture.filter.setPreciseMode(false);
        fixture.direct(first, 64);
        fixture.inventory.add(first, 8);
        fixture.inventory.add(second, 9);
        fixture.inventory.add(AEItemKey.of(Items.RAW_IRON), 64);
        when(fixture.service.getCachedInventory()).thenReturn(fixture.inventory);
        var selected = fixture.collect(100);
        assertEquals(2, selected.size());
        assertEquals(Set.of(first, second), selected.stream().map(entry -> entry.key).collect(java.util.stream.Collectors.toSet()));
        assertTrue(selected.stream().allMatch(entry -> entry.marked && !entry.smelting));
        assertEquals(17, selected.stream().mapToInt(entry -> entry.remaining).sum());
        verify(fixture.service).getCachedInventory();
        verifyNoInteractions(fixture.storage);

        var occupied = new Fixture();
        occupied.filter.setFilterMode(Ae2InputFilter.FilterMode.DISABLED);
        occupied.filter.setPreciseMode(true);
        occupied.holder.setAeInputNbtIgnore(false);
        occupied.filter.setGlobalNetworkStock(true);
        occupied.filter.setGlobalReserveAmount(10);
        for (int index = 0; index < 96; index++) {
            occupied.inventory.add(namedComb("occupied_" + index), 1000);
        }
        when(occupied.service.getCachedInventory()).thenReturn(occupied.inventory);
        var initial = occupied.collect(100);
        assertEquals(6, initial.size());
        var directory = List.copyOf(occupied.buffers.borrowScanCandidateKeys());
        var cursor = directory.get(25);
        List<AEItemKey> refillKeys = List.of(directory.get(70), directory.get(4), directory.get(40));
        List<IInventorySlot> occupiedSlots = new ArrayList<>();
        for (int index = 0; index < 18; index++) {
            var slot = BasicInventorySlot.at(null, 0, 0);
            if (index < refillKeys.size()) slot.setStack(refillKeys.get(index).toStack(60));
            else if (index == 3) slot.setStack(refillKeys.getFirst().toStack(60));
            else slot.setStack(cursor.toStack(64));
            occupiedSlots.add(slot);
        }
        occupied.inputSlots = occupiedSlots;
        for (var expectedCursor : new AEItemKey[]{cursor, refillKeys.get(1), null}) {
            occupied.holder.setInputCombCandidateCursor(expectedCursor);
            clearInvocations(occupied.backoff);
            List<AEItemKey> expected = new ArrayList<>();
            Ae2CursorScan.collectPrioritizedRotating(expected, new HashSet<>(),
                    List.of(), directory, null, expectedCursor, 36, refillKeys::contains);
            var projected = occupied.collect(101);
            assertEquals(expected, projected.stream().map(entry -> entry.key).toList());
            assertTrue(projected.stream().allMatch(entry -> entry.remaining == 64
                    && entry.reserveFloor == 10 && !entry.resourceDeferred));
            verify(occupied.backoff, times(3)).shouldSkip(any(), anyLong());
        }
        occupied.holder.setInputCombCandidateCursor(cursor);
        occupied.holder.setAeInputNbtIgnore(true);
        assertEquals(3, occupied.collect(102).size());
        verifyNoInteractions(occupied.storage);

        occupiedSlots.getFirst().setEmpty();
        var withEmptyLane = occupied.collect(103);
        assertEquals(36, withEmptyLane.size());
        assertTrue(withEmptyLane.stream().anyMatch(entry -> !refillKeys.contains(entry.key)));
        occupiedSlots.getFirst().setStack(refillKeys.getFirst().toStack(60));
        occupiedSlots.get(1).setStack(cursor.toStack(64));
        List<AEItemKey> changedRefills = List.of(refillKeys.getFirst(), refillKeys.get(2));
        List<AEItemKey> expectedChanged = new ArrayList<>();
        var currentCursor = (AEItemKey) occupied.holder.getInputCombCandidateCursor();
        Ae2CursorScan.collectPrioritizedRotating(expectedChanged, new HashSet<>(),
                List.of(), directory, null, currentCursor, 36, changedRefills::contains);
        assertEquals(expectedChanged, occupied.collect(104).stream().map(entry -> entry.key).toList());
        occupied.holder.setInputCombCandidateCursor(currentCursor);
        occupied.buffers.invalidateScanCandidateCache();
        assertEquals(expectedChanged, occupied.collect(105).stream().map(entry -> entry.key).toList());

        var replacement = namedComb("replacement_after_refresh");
        occupied.inventory.add(replacement, 1000);
        occupiedSlots.get(4).setStack(replacement.toStack(60));
        var refreshed = occupied.collect(110);
        assertTrue(refreshed.stream().anyMatch(entry -> entry.key.equals(replacement)));
        assertEquals(3, refreshed.size());
        verifyNoInteractions(occupied.storage);

        var customSlot = mock(IInventorySlot.class);
        when(customSlot.getStack()).thenReturn(cursor.toStack(60));
        when(customSlot.getLimit(any())).thenReturn(64);
        occupiedSlots.set(5, customSlot);
        assertEquals(36, occupied.collect(111).size());
        occupiedSlots.set(5, BasicInventorySlot.at(null, 0, 0));
        occupiedSlots.get(5).setStack(cursor.toStack(64));
        var unreadable = spy(BasicInventorySlot.at(null, 0, 0));
        unreadable.setStack(cursor.toStack(60));
        doThrow(new IllegalStateException("temporary lane read failure")).when(unreadable).getStack();
        occupiedSlots.set(5, unreadable);
        assertEquals(3, occupied.collect(112).size());
        doCallRealMethod().when(unreadable).getStack();
        assertEquals(4, occupied.collect(113).size());
    }

    @Test
    void componentVariantsKeepIndependentCombProcessabilityResults() {
        var fixture = new Fixture();
        var rejected = typedComb("same_type", false, "rejected");
        var accepted = typedComb("same_type", false, "processable");
        fixture.inventory.add(rejected, 8);
        fixture.inventory.add(accepted, 9);
        when(fixture.service.getCachedInventory()).thenReturn(fixture.inventory);
        when(fixture.host.productivebeesgenesis$canProcessInput(any())).thenAnswer(call -> {
            ItemStack input = call.getArgument(0);
            return input.get(DataComponents.CUSTOM_NAME).getString().equals("processable");
        });

        var selected = fixture.collectWithoutFilter(100);

        assertEquals(List.of(accepted), selected.stream().map(entry -> entry.key).toList());
        verify(fixture.host, times(2)).productivebeesgenesis$canProcessInput(any());
    }

    @Test
    void candidateReserveIsRecheckedAgainstExternalChangesBeforeExactCommit() {
        var fixture = new Fixture();
        fixture.holder.setAeInputNbtIgnore(false);
        var key = namedComb("reserved");
        fixture.filter.setFilterMode(Ae2InputFilter.FilterMode.WHITELIST);
        fixture.filter.setPreciseMode(true);
        fixture.direct(key, 32);
        fixture.filter.setDirectReserveAmountAt(0, 90);
        fixture.filter.toggleDirectNetworkStockAt(0);
        fixture.inventory.add(key, 1_000);
        when(fixture.service.getCachedInventory()).thenReturn(fixture.inventory);
        long[] live = {100};
        when(fixture.storage.extract(eq(key), anyLong(), any(), any())).thenAnswer(call -> {
            long extracted = Math.min((long) call.getArgument(1), live[0]);
            if (call.getArgument(2) == Actionable.MODULATE) live[0] -= extracted;
            return extracted;
        });
        var selected = fixture.collect(100);
        assertEquals(1, selected.size());
        var entry = selected.getFirst();
        assertEquals(90, entry.reserveFloor);
        assertEquals(32, entry.remaining);
        verifyNoInteractions(fixture.service, fixture.storage);
        live[0] = 95;
        var slot = BasicInventorySlot.at(null, 0, 0);
        Ae2InputExecution.pullBatchForType(fixture.level, fixture.holder, key, entry.remaining,
                entry.reserveFloor, fixture.storage, IActionSource.empty(), List.of(slot),
                new long[] {64}, null, key.toStack(1), 0, BlockPos.ZERO, null,
                fixture.buffers.fingerprintCache, fixture.buffers.extractBudget, 1L);
        assertEquals(5, slot.getCount());
        assertEquals(90, live[0]);
        assertEquals(1_000, fixture.inventory.get(key));
        assertFalse(fixture.holder.getPendingItemBuffer().isBlocked());
        assertEquals(0, fixture.holder.getPendingItemBuffer().getTotalAmount());
        var calls = inOrder(fixture.storage);
        calls.verify(fixture.storage).extract(eq(key), eq(122L), eq(Actionable.SIMULATE), any());
        calls.verify(fixture.storage).extract(eq(key), eq(5L), eq(Actionable.MODULATE), any());
        calls.verifyNoMoreInteractions();
    }

    @Test
    void compiledFilterKeepsLiveStockDynamicAndOldConfigurationCoherent() {
        var filter = new Ae2InputFilter();
        var iron = AEItemKey.of(Items.IRON_INGOT);
        var gold = AEItemKey.of(Items.GOLD_INGOT);
        var copper = AEItemKey.of(Items.COPPER_INGOT);
        filter.setFilterMode(Ae2InputFilter.FilterMode.WHITELIST);
        filter.setPreciseMode(true);
        direct(filter, 0, iron, 40);
        direct(filter, 1, iron, 25);
        direct(filter, 2, gold, 8);
        filter.setDirectReserveAmountAt(0, 30);
        filter.toggleDirectNetworkStockAt(0);
        var original = filter.pullSnapshot(false);
        var decision = new Ae2PullDecision();
        assertEquals(65, original.pullLimit(iron, 100, false, decision));
        assertEquals(10, original.pullLimit(iron, 40, false, decision));
        assertEquals(0, original.pullLimit(iron, 20, false, decision));
        assertEquals(30, decision.reserveFloor);
        filter.setDirectVisibleAmountAt(0, 999);
        assertSame(original, filter.pullSnapshot(false));

        filter.setDirectAmountAt(1, 90);
        filter.setDirectReserveAmountAt(0, 50);
        filter.resolveDirectKey(2, copper);
        var revised = filter.pullSnapshot(false);
        assertNotSame(original, revised);
        assertEquals(50, revised.pullLimit(iron, 100, false, decision));
        assertEquals(65, original.pullLimit(iron, 100, false, decision));
        // gold 尚未在旧快照中查过：冷查询也必须使用原数组和原解析键。
        assertEquals(8, original.pullLimit(gold, 100, false, decision));
        assertEquals(Ae2InputFilter.PULL_DISALLOWED, revised.pullLimit(gold, 100, false, decision));
        assertEquals(8, revised.pullLimit(copper, 100, false, decision));
        filter.toggleDirectUnlimitedAt(0);
        assertEquals(450, filter.pullSnapshot(false).pullLimit(iron, 500, false, decision));
        assertTrue(decision.unlimited);
        filter.setFilterMode(Ae2InputFilter.FilterMode.BLACKLIST);
        assertEquals(Ae2InputFilter.PULL_DISALLOWED, filter.pullSnapshot(false).pullLimit(iron, 500, false, decision));
        assertEquals(50, revised.pullLimit(iron, 100, false, decision));
    }

    @Test
    void preciseReserveCollectionKeepsDemandAndReadsLiveStockOnlyBeforeCommit() {
        for (boolean globalReserve : List.of(false, true)) {
            var fixture = new Fixture();
            var key = namedComb("live_stock");
            fixture.filter.setFilterMode(Ae2InputFilter.FilterMode.WHITELIST);
            fixture.filter.setPreciseMode(true);
            fixture.holder.setAeInputNbtIgnore(false);
            fixture.direct(key, 64);
            if (globalReserve) {
                fixture.filter.setGlobalReserveAmount(10);
                fixture.filter.setGlobalNetworkStock(true);
            } else {
                fixture.filter.setDirectReserveAmountAt(0, 10);
                fixture.filter.toggleDirectNetworkStockAt(0);
            }
            fixture.inventory.add(key, 1);
            when(fixture.service.getCachedInventory()).thenReturn(fixture.inventory);
            long[] live = {30};
            when(fixture.storage.extract(eq(key), anyLong(), any(), any())).thenAnswer(call -> {
                long extracted = Math.min((long) call.getArgument(1), live[0]);
                if (call.getArgument(2) == Actionable.MODULATE) {
                    live[0] -= extracted;
                }
                return extracted;
            });
            var snapshot = fixture.filter.pullSnapshot(false);

            var first = fixture.collect(100);
            assertEquals(1, first.size());
            assertEquals(64, first.getFirst().remaining);
            assertEquals(10, first.getFirst().reserveFloor);
            verifyNoInteractions(fixture.service, fixture.storage);
            var firstSlot = BasicInventorySlot.at(null, 0, 0);
            Ae2InputExecution.pullBatchForType(fixture.level, fixture.holder, key,
                    first.getFirst().remaining, first.getFirst().reserveFloor, fixture.storage,
                    IActionSource.empty(), List.of(firstSlot), new long[] {64}, null, key.toStack(1),
                    0, BlockPos.ZERO, null, fixture.buffers.fingerprintCache,
                    fixture.buffers.extractBudget, 1L);
            assertEquals(20, firstSlot.getCount());
            assertEquals(10, live[0]);

            live[0] = 15;
            clearInvocations(fixture.service, fixture.storage);
            var next = fixture.collect(101);
            assertEquals(1, next.size());
            assertEquals(64, next.getFirst().remaining);
            assertEquals(10, next.getFirst().reserveFloor);
            assertSame(snapshot, fixture.filter.pullSnapshot(false));
            verifyNoInteractions(fixture.service, fixture.storage);
            var nextSlot = BasicInventorySlot.at(null, 0, 0);
            Ae2InputExecution.pullBatchForType(fixture.level, fixture.holder, key,
                    next.getFirst().remaining, next.getFirst().reserveFloor, fixture.storage,
                    IActionSource.empty(), List.of(nextSlot), new long[] {64}, null, key.toStack(1),
                    0, BlockPos.ZERO, null, fixture.buffers.fingerprintCache,
                    fixture.buffers.extractBudget, 1L);
            assertEquals(5, nextSlot.getCount());
            assertEquals(10, live[0]);
            assertEquals(1, fixture.inventory.get(key));
            assertFalse(fixture.holder.getPendingItemBuffer().isBlocked());
            assertEquals(0, fixture.holder.getPendingItemBuffer().getTotalAmount());
            var calls = inOrder(fixture.storage);
            calls.verify(fixture.storage).extract(eq(key), eq(74L), eq(Actionable.SIMULATE), any());
            calls.verify(fixture.storage).extract(eq(key), eq(5L), eq(Actionable.MODULATE), any());
            calls.verifyNoMoreInteractions();
        }
    }

    @Test
    void healthyReserveWaitDoesNotDelayRefillAfterRepeatedEmptyRounds() {
        for (boolean globalReserve : List.of(false, true)) {
            var fixture = new Fixture();
            var key = namedComb("reserve_wait");
            fixture.filter.setFilterMode(Ae2InputFilter.FilterMode.WHITELIST);
            fixture.filter.setPreciseMode(true);
            fixture.holder.setAeInputNbtIgnore(false);
            fixture.direct(key, 64);
            if (globalReserve) {
                fixture.filter.setGlobalReserveAmount(10);
                fixture.filter.setGlobalNetworkStock(true);
            } else {
                fixture.filter.setDirectReserveAmountAt(0, 10);
                fixture.filter.toggleDirectNetworkStockAt(0);
            }
            when(fixture.host.productivebeesgenesis$getAe2Level()).thenReturn(fixture.level);
            when(fixture.host.productivebeesgenesis$getAe2BlockPos()).thenReturn(BlockPos.ZERO);
            long[] live = {10};
            when(fixture.storage.extract(eq(key), anyLong(), any(), any())).thenAnswer(call -> {
                long extracted = Math.min((long) call.getArgument(1), live[0]);
                if (call.getArgument(2) == Actionable.MODULATE) {
                    live[0] -= extracted;
                }
                return extracted;
            });
            var slot = BasicInventorySlot.at(null, 0, 0);
            fixture.inputSlots = List.of(slot);
            var fairness = new Ae2InputFairnessScheduler();
            try (var health = mockStatic(Ae2StorageHealth.class, CALLS_REAL_METHODS)) {
                health.when(() -> Ae2StorageHealth.isPathological(anyLong())).thenReturn(false);
                for (long tick = 100; tick < 106; tick++) {
                    when(fixture.level.getGameTime()).thenReturn(tick);
                    fairness.roll(tick);
                    var result = Ae2InputExecution.execute(fixture.host, fixture.holder,
                            fixture.buffers, fixture.collect(tick), fixture.buffers.inputLaneSnapshot(), List.of(slot), fixture.storage,
                            fixture.backoff, fairness, 64, 64, 64, IActionSource.empty());
                    assertEquals(0, result.totalPulled());
                    assertEquals(10, live[0]);
                    assertTrue(slot.isEmpty());
                    assertEquals(0, fixture.backoff.size());
                }
                verify(fixture.backoff, never()).recordFailure(any(), anyLong());
                verify(fixture.storage, never()).extract(any(), anyLong(), eq(Actionable.MODULATE), any());

                live[0] = 17;
                when(fixture.level.getGameTime()).thenReturn(106L);
                fairness.roll(106);
                var refilled = Ae2InputExecution.execute(fixture.host, fixture.holder,
                        fixture.buffers, fixture.collect(106), fixture.buffers.inputLaneSnapshot(), List.of(slot), fixture.storage,
                        fixture.backoff, fairness, 64, 64, 64, IActionSource.empty());
                assertEquals(7, refilled.totalPulled());
                assertEquals(7, slot.getCount());
                assertTrue(key.matches(slot.getStack()));
                assertEquals(10, live[0]);
                assertEquals(0, fixture.backoff.size());
                assertFalse(fixture.holder.getPendingItemBuffer().isBlocked());
                assertEquals(0, fixture.holder.getPendingItemBuffer().getTotalAmount());
            } finally {
                Ae2NetworkWorkCoordinator.clearAll();
            }
        }
    }

    @Test
    void multiTypeReservedCandidatesUseAvailableDemandAndResumeAfterReplenishment() {
        var fixture = new Fixture();
        when(fixture.host.productivebeesgenesis$getAe2Level()).thenReturn(fixture.level);
        when(fixture.host.productivebeesgenesis$getAe2BlockPos()).thenReturn(BlockPos.ZERO);
        fixture.filter.setFilterMode(Ae2InputFilter.FilterMode.WHITELIST);
        fixture.filter.setPreciseMode(true);
        fixture.holder.setAeInputNbtIgnore(false);
        List<AEItemKey> keys = new ArrayList<>();
        Map<AEItemKey, Long> stock = new HashMap<>();
        for (int index = 0; index < 5; index++) {
            var key = namedComb("reserved_" + index);
            keys.add(key);
            direct(fixture.filter, index, key, 1216);
            fixture.filter.toggleDirectUnlimitedAt(index);
            fixture.filter.toggleDirectNetworkStockAt(index);
            fixture.filter.setDirectReserveAmountAt(index, 10);
            stock.put(key, index < 2 ? 586L : 10L);
            fixture.inventory.add(key, 1);
        }
        when(fixture.service.getCachedInventory()).thenReturn(fixture.inventory);
        when(fixture.storage.extract(any(), anyLong(), any(), any())).thenAnswer(call -> {
            AEItemKey key = call.getArgument(0);
            long available = stock.getOrDefault(key, 0L);
            long extracted = Math.min((long) call.getArgument(1), available);
            if (call.getArgument(2) == Actionable.MODULATE) {
                stock.put(key, available - extracted);
            }
            return extracted;
        });
        List<IInventorySlot> slots = new ArrayList<>();
        for (int index = 0; index < 18; index++) {
            slots.add(BasicInventorySlot.at(null, 0, 0));
        }
        var fairness = new Ae2InputFairnessScheduler();
        var candidates = Ae2InputCandidatePolicy.collect(fixture.host, fixture.holder, fixture.buffers,
                fixture.level, fixture.service, fixture.storage, 100, 1152, slots,
                fixture.filter, true, fixture.backoff, IActionSource.empty());
        assertEquals(List.of(keys.get(0), keys.get(1)),
                candidates.stream().map(entry -> entry.key).toList());
        assertEquals(List.of(576, 576), candidates.stream().map(entry -> entry.remaining).toList());
        fairness.roll(100);
        try (var health = mockStatic(Ae2StorageHealth.class, CALLS_REAL_METHODS)) {
            health.when(() -> Ae2StorageHealth.isPathological(anyLong())).thenReturn(false);
            var first = Ae2InputExecution.execute(fixture.host, fixture.holder, fixture.buffers,
                    candidates, fixture.buffers.inputLaneSnapshot(), slots, fixture.storage, fixture.backoff, fairness,
                    1152, 1152, 64, IActionSource.empty());
            assertEquals(1152, first.totalPulled());
            assertEquals(9, slots.stream().filter(slot -> keys.get(0).matches(slot.getStack())).count());
            assertEquals(9, slots.stream().filter(slot -> keys.get(1).matches(slot.getStack())).count());
            assertTrue(slots.stream().noneMatch(IInventorySlot::isEmpty));
            for (var key : keys) {
                assertEquals(10L, stock.get(key));
            }

            slots.getFirst().setStackSize(60, Action.EXECUTE);
            stock.put(keys.get(0), 14L);
            stock.put(keys.get(2), 74L);
            when(fixture.level.getGameTime()).thenReturn(101L);
            clearInvocations(fixture.storage);
            var topUp = Ae2InputCandidatePolicy.collect(fixture.host, fixture.holder, fixture.buffers,
                    fixture.level, fixture.service, fixture.storage, 101, 4, slots,
                    fixture.filter, true, fixture.backoff, IActionSource.empty());
            assertEquals(List.of(keys.get(0)), topUp.stream().map(entry -> entry.key).toList());
            assertEquals(4, topUp.getFirst().remaining);
            verify(fixture.storage, times(1)).extract(eq(keys.get(0)), eq(Long.MAX_VALUE), eq(Actionable.SIMULATE), any());
            verifyNoMoreInteractions(fixture.storage);
            fairness.roll(101);
            var toppedUp = Ae2InputExecution.execute(fixture.host, fixture.holder, fixture.buffers,
                    topUp, fixture.buffers.inputLaneSnapshot(), slots, fixture.storage, fixture.backoff, fairness,
                    4, 4, 64, IActionSource.empty());
            assertEquals(4, toppedUp.totalPulled());
            assertEquals(64, slots.getFirst().getCount());
            assertEquals(10L, stock.get(keys.get(0)));
            assertEquals(74L, stock.get(keys.get(2)));

            slots.getFirst().setEmpty();
            stock.put(keys.get(2), 74L);
            when(fixture.level.getGameTime()).thenReturn(102L);
            var replenished = Ae2InputCandidatePolicy.collect(fixture.host, fixture.holder, fixture.buffers,
                    fixture.level, fixture.service, fixture.storage, 102, 64, slots,
                    fixture.filter, true, fixture.backoff, IActionSource.empty());
            assertEquals(List.of(keys.get(2)), replenished.stream().map(entry -> entry.key).toList());
            assertEquals(64, replenished.getFirst().remaining);
            fairness.roll(102);
            var resumed = Ae2InputExecution.execute(fixture.host, fixture.holder, fixture.buffers,
                    replenished, fixture.buffers.inputLaneSnapshot(), slots, fixture.storage, fixture.backoff, fairness,
                    64, 64, 64, IActionSource.empty());
            assertEquals(64, resumed.totalPulled());
            assertTrue(keys.get(2).matches(slots.getFirst().getStack()));
            assertEquals(64, slots.getFirst().getCount());
            assertEquals(10L, stock.get(keys.get(2)));
            assertFalse(fixture.holder.getPendingItemBuffer().isBlocked());
            assertEquals(0, fixture.holder.getPendingItemBuffer().getTotalAmount());
        } finally {
            Ae2NetworkWorkCoordinator.clearAll();
        }
    }

    @Test
    void fuzzyReservedVariantsAtTheFloorDoNotOccupyLanesAndResumeAfterRefill() {
        // 本测试验证库存与车道分配；候选探针和实际提取都不以 Mockito 的调用耗时限流。
        try (var budgets = mockConstruction(Ae2ExtractBudget.class, (budget, context) ->
                when(budget.canExtractNow(anyLong(), anyInt(), anyLong())).thenReturn(true));
                var probes = mockConstruction(Ae2StockProbePolicy.class, (policy, context) ->
                        when(policy.shouldProbe(anyLong(), any())).thenReturn(true));
                var coordinator = mockStatic(Ae2NetworkWorkCoordinator.class, CALLS_REAL_METHODS)) {
            coordinator.when(() -> Ae2NetworkWorkCoordinator.recordResolvedExtractCost(
                    any(), anyLong(), anyLong(), anyLong())).thenAnswer(call -> null);
            var fixture = new Fixture();
            when(fixture.host.productivebeesgenesis$getAe2Level()).thenReturn(fixture.level);
            when(fixture.host.productivebeesgenesis$getAe2BlockPos()).thenReturn(BlockPos.ZERO);
            fixture.filter.setFilterMode(Ae2InputFilter.FilterMode.WHITELIST);
            fixture.filter.setPreciseMode(false);
            fixture.holder.setAeInputNbtIgnore(false);
            var ironBlock = typedComb("iron", true, "reserved");
            var goldBlock = typedComb("gold", true, "reserved");
            var ironComb = typedComb("iron", false, "reserved");
            var goldComb = typedComb("gold", false, "reserved");
            Map<AEItemKey, Long> stock = new HashMap<>();
            var blocks = List.of(ironBlock, goldBlock);
            for (int index = 0; index < blocks.size(); index++) {
                var key = blocks.get(index);
                direct(fixture.filter, index, key, 64);
                fixture.filter.toggleDirectUnlimitedAt(index);
                fixture.filter.toggleDirectNetworkStockAt(index);
                fixture.filter.setDirectReserveAmountAt(index, 10);
                stock.put(key, 138L);
            }
            stock.put(ironComb, 10L);
            stock.put(goldComb, 10L);
            for (var key : stock.keySet()) {
                fixture.inventory.add(key, 1);
            }
            when(fixture.service.getCachedInventory()).thenReturn(fixture.inventory);
            when(fixture.storage.extract(any(), anyLong(), any(), any())).thenAnswer(call -> {
                AEItemKey key = call.getArgument(0);
                long available = stock.getOrDefault(key, 0L);
                long extracted = Math.min((long) call.getArgument(1), available);
                if (call.getArgument(2) == Actionable.MODULATE) {
                    stock.put(key, available - extracted);
                }
                return extracted;
            });
            List<IInventorySlot> slots = new ArrayList<>();
            for (int index = 0; index < 4; index++) {
                var slot = BasicInventorySlot.at(null, 0, 0);
                assertEquals(64, slot.getLimit(ironBlock.toStack(1)));
                slots.add(slot);
            }
            var fairness = new Ae2InputFairnessScheduler();
            try (var health = mockStatic(Ae2StorageHealth.class, CALLS_REAL_METHODS)) {
                health.when(() -> Ae2StorageHealth.isPathological(anyLong())).thenReturn(false);
                var candidates = Ae2InputCandidatePolicy.collect(fixture.host, fixture.holder, fixture.buffers,
                        fixture.level, fixture.service, fixture.storage, 100, 256, slots,
                        fixture.filter, true, fixture.backoff, IActionSource.empty());
                assertEquals(blocks, candidates.stream().map(entry -> entry.key).toList());
                assertEquals(List.of(128, 128), candidates.stream().map(entry -> entry.remaining).toList());
                fairness.roll(100);
                var filled = Ae2InputExecution.execute(fixture.host, fixture.holder, fixture.buffers,
                        candidates, fixture.buffers.inputLaneSnapshot(), slots, fixture.storage, fixture.backoff, fairness,
                        256, 256, 64, IActionSource.empty());
                assertEquals(256, filled.totalPulled());
                assertEquals(2, slots.stream().filter(slot -> ironBlock.matches(slot.getStack())).count());
                assertEquals(2, slots.stream().filter(slot -> goldBlock.matches(slot.getStack())).count());
                assertTrue(slots.stream().noneMatch(IInventorySlot::isEmpty));
                for (long remaining : stock.values()) {
                    assertEquals(10, remaining);
                }

                slots.getFirst().setEmpty();
                stock.put(ironComb, 74L);
                when(fixture.level.getGameTime()).thenReturn(101L);
                var replenished = Ae2InputCandidatePolicy.collect(fixture.host, fixture.holder, fixture.buffers,
                        fixture.level, fixture.service, fixture.storage, 101, 64, slots,
                        fixture.filter, true, fixture.backoff, IActionSource.empty());
                assertEquals(List.of(ironComb), replenished.stream().map(entry -> entry.key).toList());
                assertEquals(64, replenished.getFirst().remaining);
                fairness.roll(101);
                var refilled = Ae2InputExecution.execute(fixture.host, fixture.holder, fixture.buffers,
                        replenished, fixture.buffers.inputLaneSnapshot(), slots, fixture.storage, fixture.backoff, fairness,
                        64, 64, 64, IActionSource.empty());
                assertEquals(64, refilled.totalPulled());
                assertTrue(ironComb.matches(slots.getFirst().getStack()));
                assertEquals(10L, stock.get(ironComb));
                assertEquals(0, fixture.holder.getPendingItemBuffer().getTotalAmount());
                assertFalse(fixture.holder.getPendingItemBuffer().isBlocked());
            } finally {
                Ae2NetworkWorkCoordinator.clearAll();
            }
        }
    }

    @Test
    void ordinaryHostClassificationUsesStableKeysAndInvalidatesForRecipeTagsAndMode() {
        var allowed = new AtomicBoolean(true);
        long originalRecipeVersion = ProductiveBeesGenesis.RECIPE_VERSION.get();
        try (var caches = mockConstruction(Ae2SmeltingInputCache.class, (cache, context) ->
                when(cache.contains(any(), any())).thenAnswer(call -> allowed.get()))) {
            var fixture = new Fixture();
            fixture.holder.setSmeltingCompatEnabled(true);
            var iron = AEItemKey.of(Items.RAW_IRON);
            var slot = BasicInventorySlot.at(null, 0, 0);
            slot.setStack(iron.toStack(1));
            fixture.inputSlots = List.of(slot);
            fixture.inventory.add(iron, 5);
            when(fixture.service.getCachedInventory()).thenReturn(fixture.inventory);
            var cache = fixture.buffers.smeltingInputCache;

            var first = fixture.collectWithoutFilter(100);
            assertEquals(List.of(iron), first.stream().map(entry -> entry.key).toList());
            assertTrue(first.getFirst().smelting);
            verify(cache).contains(fixture.level, iron);

            fixture.inventory.add(iron, 7);
            clearInvocations(cache);
            var quantityRefresh = fixture.collectWithoutFilter(110);
            assertEquals(12, quantityRefresh.getFirst().remaining);
            verifyNoInteractions(cache);

            allowed.set(false);
            ProductiveBeesGenesis.RECIPE_VERSION.incrementAndGet();
            assertTrue(fixture.collectWithoutFilter(111).isEmpty());
            verify(cache).contains(fixture.level, iron);

            allowed.set(true);
            fixture.holder.setSmeltingCompatEnabled(false);
            clearInvocations(cache);
            assertTrue(fixture.collectWithoutFilter(112).isEmpty());
            verifyNoInteractions(cache);
            fixture.holder.setSmeltingCompatEnabled(true);
            assertEquals(List.of(iron), fixture.collectWithoutFilter(113).stream()
                    .map(entry -> entry.key).toList());
            verify(cache).contains(fixture.level, iron);

            clearInvocations(cache);
            assertTrue(fixture.holder.getAeTagFilter().apply("", "test:blocked"));
            assertEquals(List.of(iron), fixture.collectWithoutFilter(114).stream()
                    .map(entry -> entry.key).toList());
            verify(cache).contains(fixture.level, iron);
            allowed.set(false);
            fixture.holder.getAeTagFilter().reset();
            clearInvocations(cache);
            assertTrue(fixture.collectWithoutFilter(115).isEmpty());
            verify(cache).contains(fixture.level, iron);
            verifyNoInteractions(fixture.storage);
        } finally {
            ProductiveBeesGenesis.RECIPE_VERSION.set(originalRecipeVersion);
        }
    }

    private static void direct(Ae2InputFilter filter, int index, AEItemKey key, int amount) {
        var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        filter.setDirectEntryFingerprintAt(index, Ae2ItemFingerprint.encode(key, registries));
        filter.resolveDirectKey(index, key);
        filter.setDirectAmountAt(index, amount);
    }

    private static AEItemKey typedComb(String bee, boolean block, String name) {
        var stack = new ItemStack(block ? ModItems.CONFIGURABLE_COMB_BLOCK.get() : ModItems.CONFIGURABLE_HONEYCOMB.get());
        stack.set(PbDataComponents.beeType(), ResourceLocation.fromNamespaceAndPath("productivebees", bee));
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(name));
        return AEItemKey.of(stack);
    }

    private static AEItemKey namedComb(String name) {
        var stack = new ItemStack(Items.HONEYCOMB);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(name));
        return AEItemKey.of(stack);
    }

    private static final class Fixture {
        final IAe2InputHost host = mock(IAe2InputHost.class);
        final Level level = mock(Level.class);
        final IStorageService service = mock(IStorageService.class);
        final MEStorage storage = mock(MEStorage.class);
        final KeyCounter inventory = new KeyCounter();
        final Ae2OutputStateHolder holder = new Ae2OutputStateHolder();
        final Ae2PushBuffers buffers = new Ae2PushBuffers();
        final Ae2InputFilter filter = holder.getOrCreateInputFilter();
        final Ae2KeyBackoffRegistry<AEItemKey> backoff = spy(new Ae2KeyBackoffRegistry<AEItemKey>());
        List<IInventorySlot> inputSlots = List.of(BasicInventorySlot.at(null, 0, 0),
                BasicInventorySlot.at(null, 0, 0), BasicInventorySlot.at(null, 0, 0));

        Fixture() {
            holder.setSmeltingCompatEnabled(false);
            when(host.productivebeesgenesis$getAe2StateHolder()).thenReturn(holder);
            when(host.productivebeesgenesis$canProcessInput(any())).thenReturn(true);
            when(level.getGameTime()).thenReturn(100L);
            when(level.registryAccess()).thenReturn(RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
        }

        void direct(AEItemKey key, int amount) {
            filter.setDirectEntryFingerprintAt(0, "candidate-test");
            filter.resolveDirectKey(0, key);
            filter.setDirectAmountAt(0, amount);
        }

        List<Ae2InputExecution.PullEntry> collect(long tick) {
            return Ae2InputCandidatePolicy.collect(host, holder, buffers, level, service, storage,
                    tick, 64, inputSlots, filter, false, backoff, IActionSource.empty());
        }

        List<Ae2InputExecution.PullEntry> collectWithoutFilter(long tick) {
            return Ae2InputCandidatePolicy.collect(host, holder, buffers, level, service, storage,
                    tick, 64, inputSlots, null, false, backoff, IActionSource.empty());
        }
    }
}
