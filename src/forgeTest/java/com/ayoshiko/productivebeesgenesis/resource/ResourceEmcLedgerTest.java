package com.ayoshiko.productivebeesgenesis.resource;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ResourceEmcLedgerTest {
    private static final BigInteger LARGE = BigInteger.ONE.shiftLeft(85).add(BigInteger.valueOf(37));
    private static final UUID OWNER = UUID.fromString("986297bc-b893-44bf-82b7-3e9541e8d95d");

    @BeforeAll
    static void loadDataVersion() {
        SharedConstants.tryDetectVersion();
    }

    private static ResourceAccount produce(ResourceAccounts accounts, BigInteger amount) {
        var account = accounts.create(OWNER, new ResourceAccount.Binding(ResourceLocation.parse("minecraft:overworld"),
                123, ResourceLocation.parse("productivebees:advanced_hive")));
        var amounts = Map.of(ResourceTypes.EMC, amount);
        var ticket = account.reserve(account.reference(), 1, new CompoundTag(), amounts);
        account.start(ticket);
        account.freeze(ticket, amounts);
        account.commit(ticket);
        return account;
    }

    @Test
    void jadeSummaryAcceptsMaxEmcDigitsWithoutExpandingUnrelatedNbtBudget() {
        var summary = new ResourceOutputStatus(ResourceOutputStatus.State.READY, true, 4, List.of(
                new ResourceStack(ResourceTypes.EMC, ResourceExactAmounts.MAX_VALUE),
                new ResourceStack(ResourceTypes.FE, Long.MAX_VALUE),
                new ResourceStack(ResourceTypes.AIR, 29),
                new ResourceStack(ResourceTypes.SOUL, 33)));
        assertEquals(summary, ResourceOutputStatus.load(summary.save()));

        var overflow = summary.save();
        overflow.getList("balances", Tag.TAG_COMPOUND).getCompound(0)
                .putString("amount", "1".repeat(ResourceExactAmounts.MAX_DECIMAL_DIGITS + 1));
        assertThrows(IllegalArgumentException.class, () -> ResourceOutputStatus.load(overflow));
        var oversized = summary.save();
        oversized.putByteArray("padding", new byte[8192]);
        assertThrows(IllegalArgumentException.class, () -> ResourceOutputStatus.load(oversized));
        var header = new ResourceOutputStatus(ResourceOutputStatus.State.READY, true, 0, List.of()).save();
        header.putByteArray("padding", new byte[8192]);
        assertThrows(IllegalArgumentException.class, () -> ResourceOutputStatus.load(header));
    }

    @Test
    void recipeAndMenuWireKeepExactDecimalAmounts() {
        var json = JsonParser.parseString("{\"bee\":\"example:emc\",\"outputs\":[{\"kind\":\"emc\",\"amount\":\"" + LARGE + "\"}]}");
        var recipe = ResourceProductionRecipe.CODEC.codec().parse(JsonOps.INSTANCE, json).result().orElseThrow();
        assertEquals(LARGE, recipe.outputs().get(0).exactAmount());
        assertThrows(ArithmeticException.class, () -> recipe.outputs().get(0).amount());
        assertThrows(ArithmeticException.class, () -> new ResourceProductionRecipe.Output(ResourceTypes.FE, LARGE, 1));
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ResourceProductionRecipe.STREAM_CODEC.encode(buffer, recipe);
            var publisher = new ResourceInventoryDelta.Publisher();
            publisher.update(Map.of(ResourceTypes.EMC, LARGE), 0).encode(buffer);
            publisher.update(Map.of(ResourceTypes.EMC, LARGE.subtract(BigInteger.ONE)), 1).encode(buffer);
            assertEquals(recipe, ResourceProductionRecipe.STREAM_CODEC.decode(buffer));
            var receiver = new ResourceInventoryDelta.Receiver();
            assertEquals(LARGE, receiver.apply(ResourceInventoryDelta.decode(buffer)).get(0).exactAmount());
            assertEquals(LARGE.subtract(BigInteger.ONE), receiver.apply(ResourceInventoryDelta.decode(buffer)).get(0).exactAmount());
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    @Test
    void partialAcceptanceAndLegacyLongWithdrawalsLeaveExactReloadableBalance() {
        var accounts = new ResourceAccounts(() -> {});
        var account = produce(accounts, LARGE);
        var accepted = LARGE.divide(BigInteger.valueOf(3));
        assertEquals(accepted, account.transferExact(account.reference(), ResourceTypes.EMC, LARGE, ticket -> accepted));
        assertEquals(Long.MAX_VALUE, account.available().get(ResourceTypes.EMC));
        account.extract(account.reference(), ResourceTypes.EMC, Long.MAX_VALUE);
        var expected = LARGE.subtract(accepted).subtract(BigInteger.valueOf(Long.MAX_VALUE));
        var reloaded = ResourceAccounts.load(accounts.save(), () -> {}).find(account.reference().sourceId());
        assertEquals(expected, reloaded.availableExact().get(ResourceTypes.EMC));
        var summary = ResourceOutputStatus.summarize(reloaded, true);
        assertEquals(expected, ResourceOutputStatus.load(summary.save()).balances().get(0).exactAmount());
        var old = produce(new ResourceAccounts(() -> {}), BigInteger.valueOf(37));
        var saved = ResourceAccountData.save(old);
        assertTrue(saved.getList("available", Tag.TAG_COMPOUND).getCompound(0).contains("amount", Tag.TAG_LONG));
        assertEquals(old.availableExact(), ResourceAccountData.load(new ResourceAccounts(() -> {}), saved).availableExact());
    }

    @Test
    void failedReceiverIsNotRetriedUntilTheUnknownAmountIsReconciled() {
        var accounts = new ResourceAccounts(() -> {});
        var account = produce(accounts, LARGE);
        var calls = new AtomicInteger();
        var failure = new IllegalStateException("receiver failed after credit");
        assertSame(failure, assertThrows(IllegalStateException.class, () ->
                account.transferExact(account.reference(), ResourceTypes.EMC, LARGE, ticket -> {
                    calls.incrementAndGet();
                    throw failure;
                })));
        var reloaded = ResourceAccounts.load(accounts.save(), () -> {}).find(account.reference().sourceId());
        assertFalse(reloaded.canExtract(reloaded.reference(), ResourceTypes.EMC));
        assertTrue(reloaded.canExtract(reloaded.reference(), ResourceTypes.FE));
        assertTrue(reloaded.availableExact().isEmpty());
        assertEquals(LARGE, reloaded.uncertainTransferExact().get(ResourceTypes.EMC));
        assertThrows(IllegalStateException.class, () ->
                reloaded.transferExact(reloaded.reference(), ResourceTypes.EMC, LARGE, ticket -> {
                    calls.incrementAndGet();
                    return LARGE;
                }));
        assertEquals(1, calls.get());
        var pending = reloaded.transferTicket();
        assertThrows(IllegalArgumentException.class, () -> reloaded.resolveTransferExact(OWNER, pending, LARGE.add(BigInteger.ONE)));
        var accepted = LARGE.divide(BigInteger.TWO);
        reloaded.resolveTransferExact(OWNER, pending, accepted);
        assertEquals(LARGE.subtract(accepted), reloaded.availableExact().get(ResourceTypes.EMC));
        assertThrows(IllegalStateException.class, () -> reloaded.resolveTransferExact(OWNER, pending, accepted));
    }
}
