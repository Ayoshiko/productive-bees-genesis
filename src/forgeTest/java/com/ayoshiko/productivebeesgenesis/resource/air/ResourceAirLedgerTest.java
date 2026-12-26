package com.ayoshiko.productivebeesgenesis.resource.air;

import com.ayoshiko.productivebeesgenesis.resource.ResourceAccount;
import com.ayoshiko.productivebeesgenesis.resource.ResourceAccounts;
import com.ayoshiko.productivebeesgenesis.resource.ResourceAirTransfer;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ResourceAirLedgerTest {
    @Test
    void uncertainAirCannotBeRetriedAfterReloadAndOnlyVerifiedRemainderReturns() {
        SharedConstants.tryDetectVersion();
        var owner = UUID.randomUUID();
        for (boolean throwsAfterAccepting : new boolean[]{false, true}) {
            var store = new ResourceAccounts(() -> {});
            var account = store.create(owner, new ResourceAccount.Binding(ResourceLocation.parse("minecraft:overworld"),
                    123, ResourceLocation.parse("productivebees:advanced_hive")));
            var amounts = Map.of(ResourceTypes.AIR, 9007199254740993L);
            var ticket = account.reserve(account.reference(), 1, new CompoundTag(), amounts);
            account.start(ticket);
            account.freeze(ticket, amounts);
            account.commit(ticket);
            var received = new AtomicInteger();
            assertThrows(IllegalStateException.class, () -> account.transfer(account.reference(), ResourceTypes.AIR, 100,
                    offer -> ResourceAirTransfer.deliver(0, 100, received::get, amount -> {
                        received.addAndGet(13);
                        if (throwsAfterAccepting) throw new IllegalStateException("after acceptance");
                    })));
            assertEquals(100, account.uncertainTransfer().get(ResourceTypes.AIR));
            assertEquals(9007199254740893L, account.available().get(ResourceTypes.AIR));
            var loaded = ResourceAccounts.load(store.save(), () -> {}).find(account.reference().sourceId());
            assertFalse(loaded.canExtract(loaded.reference(), ResourceTypes.AIR));
            assertTrue(loaded.canExtract(loaded.reference(), ResourceTypes.SOURCE));
            assertEquals(100, loaded.uncertainTransfer().get(ResourceTypes.AIR));
            assertThrows(IllegalStateException.class, () -> loaded.transfer(loaded.reference(), ResourceTypes.AIR, 100,
                    offer -> received.addAndGet(100)));
            assertEquals(13, received.get());
            var pending = loaded.transferTicket();
            loaded.resolveTransfer(owner, pending, received.get());
            assertEquals(9007199254740980L, loaded.available().get(ResourceTypes.AIR));
            assertTrue(loaded.canExtract(loaded.reference(), ResourceTypes.AIR));
            assertThrows(IllegalStateException.class, () -> loaded.resolveTransfer(owner, pending, received.get()));
        }
    }
}
