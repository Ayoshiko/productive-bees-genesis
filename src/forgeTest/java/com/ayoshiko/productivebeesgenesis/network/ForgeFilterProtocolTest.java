package com.ayoshiko.productivebeesgenesis.network;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ForgeFilterProtocolTest {
    private static final BlockPos POS = new BlockPos(-173, 69, 1025);
    private static final ResourceLocation CHANNEL = ResourceLocation.tryParse("productivebeesgenesis:main");

    @BeforeAll
    static void loadDataVersion() {
        SharedConstants.tryDetectVersion();
    }

    @Test
    void sparseFilterAndLongStockKeepTheirScreenMetadata() {
        var packet = new SyncAeInputFilterEntriesPayload(POS, 2, true, List.of(0, 1023),
                List.of("productivebees:gold#block", "@{id:'productivebees:comb',tag:{name:'金蜂🐝'}}"),
                List.of(0L, 8192L), List.of(0L, Long.MAX_VALUE), List.of(0L, 1L << 55),
                List.of(false, true), List.of(false, true), List.of(true, false), false, true, Long.MAX_VALUE);
        var frames = new ArrayList<>();
        Ae2FilterSyncPart.send(packet, frames::add);
        assertEquals(List.of(packet), frames);
        assertEquals(packet, roundTrip(packet, SyncAeInputFilterEntriesPayload::encode, SyncAeInputFilterEntriesPayload::decode));
        var amount = new SetAeInputFilterAmountPayload(POS, 1023, Long.MAX_VALUE, true);
        assertEquals(amount, roundTrip(amount, SetAeInputFilterAmountPayload::encode, SetAeInputFilterAmountPayload::decode));
        var entry = new SetAeInputFilterEntryPayload(POS, Optional.of(ResourceLocation.tryParse("productivebees:gold")),
                Optional.of("蜂".repeat(4096)), false, 1023, SetAeInputFilterEntryPayload.OperationType.ADD);
        assertEquals(entry, roundTrip(entry, SetAeInputFilterEntryPayload::encode, SetAeInputFilterEntryPayload::decode));
    }

    @Test
    void configurationRoundTripRetainsRequestIdentityBaselinePageAndGeneration() {
        var packet = new FilterConfigSyncPayload("WHITELIST", List.of("productivebees:gold", "productivebees:iron"),
                UUID.randomUUID(), "f".repeat(64), true, 63, (1L << 48) + 7L);
        assertEquals(packet, roundTrip(packet, FilterConfigSyncPayload::encode, FilterConfigSyncPayload::decode));
        var reply = new FilterConfigResultPayload(packet.request(), false, "designer.filter_conflict", "{name:'蜜蜂'}");
        assertEquals(reply, roundTrip(reply, FilterConfigResultPayload::encode, FilterConfigResultPayload::decode));
    }

    @Test
    void allSupportedOperationsKeepTheirOrdinals() {
        for (var operation : SetAeInputFilterEntryPayload.OperationType.values()) {
            var packet = new SetAeInputFilterEntryPayload(POS, Optional.empty(), false, 0, operation);
            assertEquals(packet, roundTrip(packet, SetAeInputFilterEntryPayload::encode, SetAeInputFilterEntryPayload::decode));
        }
        for (var operation : CycleAeOutputPayload.OutputType.values()) {
            var packet = new CycleAeOutputPayload(POS, operation);
            assertEquals(packet, roundTrip(packet, CycleAeOutputPayload::encode, CycleAeOutputPayload::decode));
        }
        for (var operation : ApiaryCageOperationPayload.OperationType.values()) {
            var packet = new ApiaryCageOperationPayload(POS, 42, operation);
            assertEquals(packet, roundTrip(packet, ApiaryCageOperationPayload::encode, ApiaryCageOperationPayload::decode));
        }
    }

    @Test
    void invalidOperationsAndMalformedBeeTypesCannotBecomeValidActions() {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (int ordinal : new int[] {-1, 5, Integer.MAX_VALUE}) {
                buffer.clear();
                buffer.writeBlockPos(POS).writeVarInt(ordinal);
                assertThrows(DecoderException.class, () -> CycleAeOutputPayload.decode(buffer));
                buffer.clear();
                buffer.writeBlockPos(POS).writeVarInt(0).writeVarInt(ordinal);
                assertThrows(DecoderException.class, () -> ApiaryCageOperationPayload.decode(buffer));
                buffer.clear();
                buffer.writeBlockPos(POS).writeBoolean(false).writeBoolean(false).writeBoolean(false);
                buffer.writeVarInt(0).writeVarInt(ordinal);
                assertThrows(DecoderException.class, () -> SetAeInputFilterEntryPayload.decode(buffer));
            }
            buffer.clear();
            buffer.writeBlockPos(POS).writeBoolean(true);
            buffer.writeUtf("invalid bee id").writeBoolean(false).writeBoolean(false);
            buffer.writeVarInt(0).writeEnum(SetAeInputFilterEntryPayload.OperationType.ADD);
            assertThrows(DecoderException.class, () -> SetAeInputFilterEntryPayload.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    @Test
    void filterReplyUsesTheSameUtf8BudgetInBothDirections() {
        UUID request = UUID.randomUUID();
        String full = "蜂".repeat(9_333) + "a";
        var accepted = new FilterConfigResultPayload(request, true, "ok", full);
        assertEquals(accepted, roundTrip(accepted, FilterConfigResultPayload::encode, FilterConfigResultPayload::decode));
        var rejected = new FilterConfigResultPayload(request, true, "ok", full + "b");
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            assertThrows(IllegalArgumentException.class, () -> rejected.encode(buffer));
            buffer.clear();
            buffer.writeUUID(request).writeBoolean(true);
            buffer.writeUtf("ok").writeUtf(rejected.snapshot());
            assertThrows(IllegalArgumentException.class, () -> FilterConfigResultPayload.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    @Test
    void largeScreenAtSixteenPagesNeedsSplittingEvenWithAsciiFingerprints() {
        var snapshot = snapshot(Collections.nCopies(16 * 18, "@" + "x".repeat(4096)));
        assertTrue(wireSize(snapshot) > Ae2FilterSyncPart.MAX_BYTES);
        assertRoundTripParts(snapshot);
    }

    @Test
    void payloadExactlyAtForgeLimitStaysWholeAndOneMoreByteSplits() {
        var entries = new ArrayList<>(Collections.nCopies(256, "@" + "x".repeat(4096)));
        var snapshot = snapshot(entries);
        int extra = wireSize(snapshot) - Ae2FilterSyncPart.MAX_BYTES;
        for (int i = 0; extra > 0; i++) {
            int remove = Math.min(3000, extra);
            entries.set(i, entries.get(i).substring(0, 4097 - remove));
            extra -= remove;
        }
        assertEquals(Ae2FilterSyncPart.MAX_BYTES, wireSize(snapshot));
        var sent = new ArrayList<>();
        Ae2FilterSyncPart.send(snapshot, sent::add);
        assertEquals(List.of(snapshot), sent);
        entries.set(0, entries.get(0) + "a");
        assertEquals(Ae2FilterSyncPart.MAX_BYTES + 1, wireSize(snapshot));
        assertRoundTripParts(snapshot);
    }

    @Test
    void fullCapacityMultibyteNbtIsAtomicAndFitsEveryRealForgePacket() {
        assertRoundTripParts(snapshot(Collections.nCopies(1024, "@" + "蜂".repeat(4096))));
    }

    @Test
    void interruptedReorderedAndReplacedTargetsLeaveNoPartialSnapshot() {
        var snapshot = snapshot(Collections.nCopies(288, "@" + "蜜".repeat(4096)));
        var frames = new ArrayList<Ae2FilterSyncPart>();
        Ae2FilterSyncPart.send(snapshot, frame -> frames.add(assertInstanceOf(Ae2FilterSyncPart.class, frame)));
        assertTrue(frames.size() >= 3);
        var receiver = new Ae2FilterSyncPart.Receiver();
        var target = new Object();
        assertNull(receiver.accept(target, frames.get(0)));
        assertNull(receiver.accept(target, frames.get(2)));
        for (int i = 1; i < frames.size(); i++) assertNull(receiver.accept(target, frames.get(i)));
        assertNull(receiver.accept(target, frames.get(0)));
        assertNull(receiver.accept(new Object(), frames.get(1)));
        for (int i = 1; i < frames.size(); i++) assertNull(receiver.accept(target, frames.get(i)));
        assertNull(receiver.accept(target, frames.get(0)));
        receiver.reset();
        for (int i = 1; i < frames.size(); i++) assertNull(receiver.accept(target, frames.get(i)));
        assertNull(receiver.accept(target, frames.get(0)));
        var second = frames.get(1);
        assertNull(receiver.accept(target, new Ae2FilterSyncPart(second.id() + 1, second.start(), second.total(), second.page())));
        for (int i = 1; i < frames.size(); i++) assertNull(receiver.accept(target, frames.get(i)));
        for (int i = 0; i < frames.size() - 1; i++) assertNull(receiver.accept(target, frames.get(i)));
        assertEquals(snapshot, receiver.accept(target, frames.get(frames.size() - 1)));
    }

    @Test
    void malformedArraysDuplicateSlotsAndInvalidTotalsNeverPublish() {
        var badLength = new SyncAeInputFilterEntriesPayload(POS, 1, true, List.of(0, 4), List.of("a"));
        var badIndex = new SyncAeInputFilterEntriesPayload(POS, 1, true, List.of(1024), List.of("a"));
        var duplicate = new SyncAeInputFilterEntriesPayload(POS, 1, true, List.of(7, 7), List.of("a", "b"));
        var oversized = new SyncAeInputFilterEntriesPayload(POS, 1, true, List.of(7), List.of("x".repeat(4098)));
        for (var packet : List.of(badLength, badIndex, duplicate, oversized)) {
            assertFalse(packet.validEntries());
            Ae2FilterSyncPart.send(packet, ignored -> fail("Invalid row reached the network"));
        }
        var target = new Object();
        var receiver = new Ae2FilterSyncPart.Receiver();
        var page = snapshot(List.of("@comb"));
        assertNull(receiver.accept(target, new Ae2FilterSyncPart(1, 0, 1025, page)));
        assertNull(receiver.accept(target, new Ae2FilterSyncPart(2, 0, 2, page)));
        assertNull(receiver.accept(target, new Ae2FilterSyncPart(2, 1, 2, page)), "Duplicate slot across pages");
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeVarInt(1025);
            assertThrows(DecoderException.class, () -> PacketIO.readList(buffer, buffer::readVarInt, 1024));
            assertThrows(EncoderException.class, () -> PacketIO.writeList(buffer,
                    Collections.nCopies(1025, 1), buffer::writeVarInt, 1024));
        } finally {
            buffer.release();
        }
    }

    private static SyncAeInputFilterEntriesPayload snapshot(List<String> entries) {
        int n = entries.size();
        return new SyncAeInputFilterEntriesPayload(POS, 1, true, IntStream.range(0, n).boxed().toList(), entries,
                Collections.nCopies(n, 8192L), Collections.nCopies(n, Long.MAX_VALUE), Collections.nCopies(n, 1L << 55),
                Collections.nCopies(n, false), Collections.nCopies(n, true), Collections.nCopies(n, true),
                true, false, Long.MAX_VALUE);
    }

    private static int wireSize(SyncAeInputFilterEntriesPayload snapshot) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeByte(0);
            snapshot.encode(buffer);
            if (buffer.writerIndex() > Ae2FilterSyncPart.MAX_BYTES) {
                assertThrows(IllegalArgumentException.class, () -> new ClientboundCustomPayloadPacket(CHANNEL, buffer));
            } else {
                assertDoesNotThrow(() -> new ClientboundCustomPayloadPacket(CHANNEL, buffer));
            }
            return buffer.writerIndex();
        } finally {
            buffer.release();
        }
    }

    private static void assertRoundTripParts(SyncAeInputFilterEntriesPayload snapshot) {
        var target = new Object();
        var receiver = new Ae2FilterSyncPart.Receiver();
        var frames = new ArrayList<Ae2FilterSyncPart>();
        Ae2FilterSyncPart.send(snapshot, packet -> frames.add(assertInstanceOf(Ae2FilterSyncPart.class, packet)));
        assertTrue(frames.size() > 1);
        for (int i = 0; i < frames.size(); i++) {
            var part = roundTrip(frames.get(i), Ae2FilterSyncPart::encode, Ae2FilterSyncPart::decode);
            var result = receiver.accept(target, part);
            if (i == frames.size() - 1) assertEquals(snapshot, result);
            else assertNull(result);
        }
    }

    private static <T> T roundTrip(T packet, BiConsumer<T, FriendlyByteBuf> encode, Function<FriendlyByteBuf, T> decode) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeByte(0);
            encode.accept(packet, buffer);
            assertDoesNotThrow(() -> new ClientboundCustomPayloadPacket(CHANNEL, buffer));
            buffer.readByte();
            T result = decode.apply(buffer);
            assertFalse(buffer.isReadable());
            return result;
        } finally {
            buffer.release();
        }
    }
}
