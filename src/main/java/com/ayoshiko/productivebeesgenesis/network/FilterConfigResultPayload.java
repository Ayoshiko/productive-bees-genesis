package com.ayoshiko.productivebeesgenesis.network;

import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerProtocol;
import net.minecraft.network.FriendlyByteBuf;

import java.util.UUID;
import java.util.function.Consumer;

public record FilterConfigResultPayload(UUID request, boolean success, String message, String snapshot) {
    public static Consumer<FilterConfigResultPayload> receiver = result -> {};

    public static FilterConfigResultPayload decode(FriendlyByteBuf b) {
        var result = new FilterConfigResultPayload(b.readUUID(), b.readBoolean(), b.readUtf(512),
                b.readUtf(BeeDesignerProtocol.MAX_BYTES));
        BeeDesignerProtocol.checkSize(result.snapshot());
        return result;
    }

    public void encode(FriendlyByteBuf b) {
        BeeDesignerProtocol.checkSize(snapshot);
        b.writeUUID(request);
        b.writeBoolean(success);
        b.writeUtf(message, 512);
        b.writeUtf(snapshot, BeeDesignerProtocol.MAX_BYTES);
    }
}
