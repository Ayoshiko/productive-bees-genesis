package com.ayoshiko.productivebeesgenesis.resource.air;

import com.ayoshiko.productivebeesgenesis.logistics.LoadedBlockEntities;
import com.ayoshiko.productivebeesgenesis.resource.ResourceAirTransfer;
import com.ayoshiko.productivebeesgenesis.resource.ResourceHiveHost;
import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeOutput;
import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeType;
import com.ayoshiko.productivebeesgenesis.resource.ResourceOutputAccess;
import com.ayoshiko.productivebeesgenesis.resource.ResourceRuntime;
import com.ayoshiko.productivebeesgenesis.resource.ResourceScalarOutput;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import com.ayoshiko.productivebeesgenesis.util.LogThrottle;
import me.desht.pneumaticcraft.api.PNCCapabilities;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;

/** 单向主动供气。账户是唯一库存，不暴露会吞掉管网回流的 IAirHandler。 */
public final class ResourceAirOutput {
    private static final Direction[] SIDES = Direction.values();
    private ResourceOutputAccess port;
    private final ResourceScalarOutput access;
    private long nextAttempt;
    private int nextSide;
    private boolean reportedFailure;

    public ResourceAirOutput(ResourceOutputAccess port) {
        this.port = port;
        access = new ResourceScalarOutput(port, ResourceTypes.AIR);
    }

    public static boolean canReceive(ServerLevel level, BlockPos pos, Direction side) {
        var receiver = receiver(level, pos, side);
        return receiver != null && receiver.simulate(1) == 1;
    }

    public void invalidate() {
        if (port != null && port.getLevel() instanceof ServerLevel level) {
            ResourceRuntime.releaseNativeOutput(level.getServer(), this);
        }
        port = null;
        access.invalidate();
    }

    public void changed() { nextAttempt = 0; }

    public static ResourceNativeOutput.Receiver receiver(ServerLevel level, BlockPos pos, Direction side) {
        var target = LoadedBlockEntities.get(level, pos);
        if (target == null) return null;
        var capability = PNCCapabilities.AIR_HANDLER_MACHINE_CAPABILITY;
        var receiver = target.getCapability(capability, side).orElse(null);
        if (receiver == null) return null;
        return new ResourceNativeOutput.Receiver() {
            private int before;
            private long offered;

            private int room() {
                float pressure = receiver.getPressure();
                float danger = receiver.getDangerPressure();
                float critical = receiver.getCriticalPressure();
                if (!Float.isFinite(pressure) || pressure >= Math.min(danger, critical)) return 0;
                return ResourceAirTransfer.room(before, receiver.getVolume(), danger, critical);
            }

            @Override
            public long simulate(long maximum) {
                validate();
                before = receiver.getAir();
                offered = maximum > 0 ? Math.min(maximum, room()) : 0;
                return offered;
            }

            @Override
            public long execute(long amount) {
                validate();
                // 预检后可能拆掉了容积升级。写入前重新核对压力边界，不拆分无回执的 addAir 调用。
                if (amount <= 0 || amount > offered || amount > room()) return 0;
                long result = ResourceAirTransfer.deliver(before, amount, receiver::getAir, receiver::addAir);
                validate();
                target.setChanged();
                return result;
            }

            @Override
            public void validate() {
                if (LoadedBlockEntities.get(level, target.getBlockPos()) != target
                        || target.getCapability(capability, side).orElse(null) != receiver) {
                    throw new IllegalStateException("Air receiver changed");
                }
            }
        };
    }

    /** 与 EMC 共用全服预算，每次只探测一面。同刻加速不能重复领预算或多次出账。 */
    public void tick() {
        var current = port;
        if (current == null || !(current.getLevel() instanceof ServerLevel level)
                || !level.getServer().isSameThread()) return;
        long now = level.getGameTime();
        if (now < nextAttempt) return;
        var host = current.sourceHost();
        var state = host == null ? null : ResourceHiveHost.existing(host);
        if (state == null || !state.nativeEject(host, ResourceNativeType.AIR)
                || state.nativeMask(host, ResourceNativeType.AIR) == 0) {
            ResourceRuntime.releaseNativeOutput(level.getServer(), this);
            return;
        }
        if (access.stored() <= 0) {
            ResourceRuntime.releaseNativeOutput(level.getServer(), this);
            nextAttempt = now + 20;
            return;
        }
        if (!ResourceRuntime.claimNativeOutput(level.getServer(), this)) return;
        nextAttempt = now + 4;
        Direction side = SIDES[nextSide];
        for (int i = 0; i < SIDES.length && !state.nativeOutput(host, ResourceNativeType.AIR, side); i++) {
            nextSide = (nextSide + 1) % SIDES.length;
            side = SIDES[nextSide];
        }
        nextSide = (nextSide + 1) % SIDES.length;
        var pos = current.getBlockPos().relative(side);
        if (!level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return;
        try {
            ResourceNativeOutput.transfer(host, ResourceTypes.AIR, side);
            reportedFailure = false;
        } catch (RuntimeException | LinkageError failure) {
            nextAttempt = now + 200;
            if (!reportedFailure) {
                reportedFailure = true;
                LogThrottle.error("resource_air_output", "空气产物口输出失败，位置 {}，接收位置 {}", current.getBlockPos(), pos, failure);
            }
        }
    }
}
