package com.ayoshiko.productivebeesgenesis.resource.ars;

import com.ayoshiko.productivebeesgenesis.logistics.LoadedBlockEntities;
import com.ayoshiko.productivebeesgenesis.port.RegisterCapabilitiesEvent;
import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeOutput;
import com.hollingsworth.arsnouveau.api.source.ISourceTile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;

/** Ars 4 的魔源接口直接挂在方块实体上，接收方没有方向参数。 */
public final class ResourceArsIntegration {
    private ResourceArsIntegration() {}

    public static boolean canReceive(ServerLevel level, BlockPos pos, Direction side) {
        var receiver = receiver(level, pos, side);
        return receiver != null && receiver.simulate(1) == 1;
    }

    public static ResourceNativeOutput.Receiver receiver(ServerLevel level, BlockPos pos, Direction side) {
        var target = LoadedBlockEntities.get(level, pos);
        if (!(target instanceof ISourceTile source) || !source.canAcceptSource()) return null;
        return new ResourceNativeOutput.Receiver() {
            @Override
            public long simulate(long maximum) {
                validate();
                return source.canAcceptSource() ? offer(maximum, source.getSource(), source.getMaxSource()) : 0;
            }

            @Override
            public long execute(long amount) {
                validate();
                if (!source.canAcceptSource()) return 0;
                int before = source.getSource();
                int offered = offer(amount, before, source.getMaxSource());
                if (offered == 0) return 0;
                int reported = source.addSource(offered);
                validate();
                target.setChanged();
                return accepted(before, offered, reported, source.getSource());
            }

            @Override
            public void validate() {
                // 魔源罐刚好填满时 canAcceptSource() 会变成 false，交接仍然有效。
                if (LoadedBlockEntities.get(level, target.getBlockPos()) != target) {
                    throw new IllegalStateException("Source receiver changed");
                }
            }
        };
    }

    // Ars 4 的 getTransferRate() 限制发送方。接收方按剩余容量接收，原生加法使用 int。
    static int offer(long maximum, int stored, int capacity) {
        if (maximum <= 0 || stored < 0 || stored >= capacity) return 0;
        return (int) Math.min(maximum, capacity - stored);
    }

    static int accepted(int before, int offered, int reported, int after) {
        // addSource 返回操作后的绝对余额。回执和同步读回不一致时由外层隔离这笔交接。
        long delta = (long) after - before;
        if (reported != after || delta < 0 || delta > offered) {
            throw new IllegalStateException("Native source delivery outcome is uncertain");
        }
        return (int) delta;
    }

    public static void register(RegisterCapabilitiesEvent event) {
        // Forge 1.20.1 没有独立的魔源能力，宿主通过 ResourceArsSourceMixin 实现 ISourceTile。
    }
}
