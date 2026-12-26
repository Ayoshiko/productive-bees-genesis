package com.ayoshiko.productivebeesgenesis.network;

import io.netty.buffer.ByteBufUtil;
import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;

import static net.minecraft.network.FriendlyByteBuf.getVarIntSize;
import static net.minecraft.network.FriendlyByteBuf.getVarLongSize;

/** Forge 1.20.1 rejects a clientbound custom payload larger than 1 MiB before packet splitting. */
record Ae2FilterSyncPart(long id, int start, int total, SyncAeInputFilterEntriesPayload page) {
    static final int MAX_BYTES = 1 << 20;
    private static final int PART_HEADER = Long.BYTES + 2 * Short.BYTES;
    private static final int MAX_ROW = 3 * NetworkSecurityConstants.MAX_FILTER_ENTRY_LENGTH + 40;
    private static final AtomicLong NEXT_ID = new AtomicLong();

    static Ae2FilterSyncPart decode(FriendlyByteBuf buffer) {
        return new Ae2FilterSyncPart(buffer.readLong(), buffer.readUnsignedShort(), buffer.readUnsignedShort(),
                SyncAeInputFilterEntriesPayload.decode(buffer));
    }

    void encode(FriendlyByteBuf buffer) {
        buffer.writeLong(id).writeShort(start).writeShort(total);
        page.encode(buffer);
    }

    /** Preserve the ordinary one-packet path, including the normal 4 x 18 slot layout. */
    static void send(SyncAeInputFilterEntriesPayload snapshot, Consumer<Object> send) {
        if (!snapshot.validEntries()) return;
        int rows = snapshot.entries().size();
        int header = headerSize(snapshot, rows);
        if (header + rows * MAX_ROW <= MAX_BYTES) {
            send.accept(snapshot);
            return;
        }
        int[] sizes = new int[rows];
        int bytes = header;
        for (int i = 0; i < rows; i++) {
            int utf8 = ByteBufUtil.utf8Bytes(snapshot.entries().get(i));
            sizes[i] = getVarIntSize(snapshot.indices().get(i)) + getVarIntSize(utf8) + utf8
                    + getVarLongSize(snapshot.amounts().get(i)) + getVarLongSize(snapshot.reserveAmounts().get(i))
                    + getVarLongSize(snapshot.visibleAmounts().get(i)) + 3;
            bytes += sizes[i];
        }
        if (bytes <= MAX_BYTES) {
            send.accept(snapshot);
            return;
        }
        long id = NEXT_ID.incrementAndGet();
        for (int start = 0; start < rows;) {
            int end = start;
            int pageBytes = PART_HEADER + header;
            while (end < rows && pageBytes + sizes[end] <= MAX_BYTES) pageBytes += sizes[end++];
            if (end == start) throw new IllegalStateException("AE2 filter entry exceeds a complete packet");
            send.accept(new Ae2FilterSyncPart(id, start, rows, slice(snapshot, start, end)));
            start = end;
        }
    }

    private static int headerSize(SyncAeInputFilterEntriesPayload p, int rows) {
        // IndexedMessageCodec discriminator, BlockPos, mode, precise, eight list lengths and defaults.
        return 1 + Long.BYTES + getVarIntSize(p.filterMode()) + 1 + 8 * getVarIntSize(rows)
                + 2 + getVarLongSize(p.globalReserveAmount());
    }

    private static SyncAeInputFilterEntriesPayload slice(SyncAeInputFilterEntriesPayload p, int start, int end) {
        return new SyncAeInputFilterEntriesPayload(p.pos(), p.filterMode(), p.preciseMode(),
                p.indices().subList(start, end), p.entries().subList(start, end), p.amounts().subList(start, end),
                p.reserveAmounts().subList(start, end), p.visibleAmounts().subList(start, end),
                p.unlimited().subList(start, end), p.networkStock().subList(start, end),
                p.processable().subList(start, end), p.unlimitedAllFallback(), p.globalNetworkStock(), p.globalReserveAmount());
    }

    /** A server enqueues each snapshot contiguously on the ordered play channel. Publish only the complete set. */
    static final class Receiver {
        private final List<SyncAeInputFilterEntriesPayload> pages = new ArrayList<>();
        private WeakReference<Object> owner;
        private long id;
        private int total;
        private int received;

        void reset() {
            pages.clear();
            owner = null;
            received = 0;
        }

        @Nullable SyncAeInputFilterEntriesPayload accept(@Nullable Object target, Ae2FilterSyncPart part) {
            var page = part.page();
            int length = page.entries().size();
            if (target == null || part.start() < 0 || part.total() > NetworkSecurityConstants.MAX_AE_INPUT_FILTER_SLOTS
                    || length == 0 || part.start() > part.total() - length || !page.validEntries()) {
                reset();
                return null;
            }
            if (part.start() == 0) {
                reset();
                owner = new WeakReference<>(target);
                id = part.id();
                total = part.total();
            } else if (owner == null || target != owner.get() || id != part.id() || total != part.total()
                    || received != part.start() || !sameSettings(pages.get(0), page)) {
                reset();
                return null;
            }
            pages.add(page);
            received += length;
            if (received != total) return null;
            var snapshot = new SyncAeInputFilterEntriesPayload(page.pos(), page.filterMode(), page.preciseMode(),
                    join(SyncAeInputFilterEntriesPayload::indices), join(SyncAeInputFilterEntriesPayload::entries),
                    join(SyncAeInputFilterEntriesPayload::amounts), join(SyncAeInputFilterEntriesPayload::reserveAmounts),
                    join(SyncAeInputFilterEntriesPayload::visibleAmounts), join(SyncAeInputFilterEntriesPayload::unlimited),
                    join(SyncAeInputFilterEntriesPayload::networkStock), join(SyncAeInputFilterEntriesPayload::processable),
                    page.unlimitedAllFallback(), page.globalNetworkStock(), page.globalReserveAmount());
            reset();
            return snapshot.validEntries() ? snapshot : null;
        }

        private static boolean sameSettings(SyncAeInputFilterEntriesPayload first, SyncAeInputFilterEntriesPayload page) {
            return first.pos().equals(page.pos()) && first.filterMode() == page.filterMode()
                    && first.preciseMode() == page.preciseMode() && first.globalNetworkStock() == page.globalNetworkStock()
                    && first.unlimitedAllFallback() == page.unlimitedAllFallback()
                    && first.globalReserveAmount() == page.globalReserveAmount();
        }

        private <T> List<T> join(Function<SyncAeInputFilterEntriesPayload, List<T>> field) {
            var result = new ArrayList<T>(total);
            for (var page : pages) result.addAll(field.apply(page));
            return result;
        }
    }
}
