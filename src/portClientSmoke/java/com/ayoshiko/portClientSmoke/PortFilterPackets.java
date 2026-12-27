package com.ayoshiko.portClientSmoke;

import com.ayoshiko.productivebeesgenesis.network.SyncAeInputFilterEntriesPayload;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.ayoshiko.portClientSmoke.PortFilterMultiplayerSmoke.check;

/** Passive observation of copies after the TCP client's vanilla decoder, before dispatch to Forge. */
final class PortFilterPackets extends ChannelInboundHandlerAdapter {
    private static final ResourceLocation CHANNEL = ResourceLocation.fromNamespaceAndPath("productivebeesgenesis", "main");
    private static final int MAX_BYTES = 1 << 20;
    private volatile Throwable failure;
    private volatile int snapshots;
    private final List<Integer> sizes = new ArrayList<>();
    private final List<Integer> starts = new ArrayList<>();
    private long id;
    private int received;
    private int totalBytes;

    void observe(Connection connection) {
        check(!connection.isMemoryConnection(), "Expected a real TCP decoder");
        connection.channel().pipeline().addAfter("decoder", "pbg_filter_observer", this);
    }

    @Override
    public void channelRead(ChannelHandlerContext context, Object message) throws Exception {
        try {
            if (message instanceof ClientboundCustomPayloadPacket packet && CHANNEL.equals(packet.getIdentifier())) {
                inspect(packet);
            }
        } catch (RuntimeException | AssertionError error) {
            failure = error;
        } finally {
            context.fireChannelRead(message);
        }
    }

    private void inspect(ClientboundCustomPayloadPacket packet) {
        var copy = packet.getData();
        try {
            int bytes = copy.readableBytes();
            if (bytes <= 65536) return;
            check(bytes <= MAX_BYTES, "Oversized Genesis packet " + bytes);
            copy.readByte(); // The Forge discriminator is deliberately not tied to its registration order.
            long group = copy.readLong();
            int start = copy.readUnsignedShort();
            int total = copy.readUnsignedShort();
            var page = SyncAeInputFilterEntriesPayload.decode(copy);
            check(PortFilterFixture.POS.equals(page.pos()) && total == PortFilterFixture.ROWS && !copy.isReadable(),
                    "Unexpected large packet in the isolated filter run");
            if (start == 0) {
                check(received == 0 && group != id, "Incomplete or repeated filter group");
                id = group;
                totalBytes = 0;
            }
            check(group == id && start == received && !page.entries().isEmpty(), "Out-of-order or empty part");
            received += page.entries().size();
            totalBytes += bytes;
            if (snapshots == 0) {
                sizes.add(bytes);
                starts.add(start);
            }
            check(received <= total, "Extra filter rows");
            if (received == total) {
                check(totalBytes > MAX_BYTES && start > 0, "Expected a multipart snapshot");
                received = 0;
                snapshots++;
            }
        } finally {
            copy.release();
        }
    }

    void verify(Map<String, Object> evidence) {
        if (failure != null) throw new AssertionError("TCP packet verification failed", failure);
        int count = snapshots;
        evidence.put("snapshots", count);
        if (count > 0) {
            evidence.put("firstPacketBytes", List.copyOf(sizes));
            evidence.put("firstPacketStartRows", List.copyOf(starts));
        }
    }
}
