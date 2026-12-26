package com.ayoshiko.productivebeesgenesis.resource.ars;

import com.ayoshiko.productivebeesgenesis.resource.ResourceAccount;
import com.ayoshiko.productivebeesgenesis.resource.ResourceAccounts;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ResourceArsIntegrationTest {
    @Test
    void nativeSourceAdditionsFitBothRequestAndIntegerCapacity() {
        assertEquals(37, ResourceArsIntegration.offer(Long.MAX_VALUE, 9963, 10000));
        assertEquals(13, ResourceArsIntegration.offer(13, 9963, 10000));
        assertEquals(1, ResourceArsIntegration.offer(Long.MAX_VALUE, Integer.MAX_VALUE - 1, Integer.MAX_VALUE));
        assertEquals(Integer.MAX_VALUE, ResourceArsIntegration.offer(Long.MAX_VALUE, 0, Integer.MAX_VALUE));
        assertEquals(0, ResourceArsIntegration.offer(1, 10000, 10000));
        assertEquals(0, ResourceArsIntegration.offer(1, 10001, 10000));
        assertEquals(0, ResourceArsIntegration.offer(1, Integer.MIN_VALUE, Integer.MAX_VALUE));
        assertEquals(0, ResourceArsIntegration.offer(1, 0, -1));
        assertEquals(0, ResourceArsIntegration.offer(0, 0, 10000));
        assertEquals(0, ResourceArsIntegration.offer(Long.MIN_VALUE, 0, 10000));
    }

    @Test
    void absoluteNativeBalancesConfirmOnlyTheActualDelta() {
        assertEquals(37, ResourceArsIntegration.accepted(9963, 37, 10000, 10000));
        assertEquals(13, ResourceArsIntegration.accepted(100, 37, 113, 113));
        assertEquals(0, ResourceArsIntegration.accepted(100, 37, 100, 100));
        assertEquals(1, ResourceArsIntegration.accepted(Integer.MAX_VALUE - 1, 1, Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertThrows(IllegalStateException.class, () -> ResourceArsIntegration.accepted(100, 37, 13, 113));
        assertThrows(IllegalStateException.class, () -> ResourceArsIntegration.accepted(100, 37, 99, 99));
        assertThrows(IllegalStateException.class, () -> ResourceArsIntegration.accepted(100, 37, 138, 138));
        assertThrows(IllegalStateException.class, () -> ResourceArsIntegration.accepted(Integer.MAX_VALUE, 1,
                Integer.MIN_VALUE, Integer.MIN_VALUE));
    }

    @Test
    void onlyContradictorySourceReceiptIsIsolatedAcrossReload() {
        SharedConstants.tryDetectVersion();
        var store = new ResourceAccounts(() -> {});
        var owner = UUID.randomUUID();
        var account = store.create(owner, new ResourceAccount.Binding(ResourceLocation.parse("minecraft:overworld"),
                123, ResourceLocation.parse("productivebees:advanced_hive")));
        var amounts = Map.of(ResourceTypes.SOURCE, 137L, ResourceTypes.AIR, 173L);
        var ticket = account.reserve(account.reference(), 1, new CompoundTag(), amounts);
        account.start(ticket);
        account.freeze(ticket, amounts);
        account.commit(ticket);
        assertEquals(37, account.transfer(account.reference(), ResourceTypes.SOURCE, 100,
                offer -> ResourceArsIntegration.accepted(9963, 100, 10000, 10000)));
        assertEquals(100, account.available().get(ResourceTypes.SOURCE));
        assertNull(account.transferTicket());
        assertThrows(IllegalStateException.class, () -> account.transfer(account.reference(), ResourceTypes.SOURCE, 50,
                offer -> ResourceArsIntegration.accepted(100, 50, 13, 113)));
        var loaded = ResourceAccounts.load(store.save(), () -> {}).find(account.reference().sourceId());
        assertEquals(Map.of(ResourceTypes.SOURCE, 50L), loaded.uncertainTransfer());
        assertFalse(loaded.canExtract(loaded.reference(), ResourceTypes.SOURCE));
        assertTrue(loaded.canExtract(loaded.reference(), ResourceTypes.AIR));
        loaded.resolveTransfer(owner, loaded.transferTicket(), 13);
        assertEquals(Map.of(ResourceTypes.SOURCE, 87L, ResourceTypes.AIR, 173L), loaded.available());
        assertTrue(loaded.canExtract(loaded.reference(), ResourceTypes.SOURCE));
    }
}
