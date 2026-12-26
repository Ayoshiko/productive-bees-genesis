package com.ayoshiko.productivebeesgenesis.resource.lightning;

import com.ayoshiko.productivebeesgenesis.logistics.LoadedBlockEntities;
import com.ayoshiko.productivebeesgenesis.port.RegisterCapabilitiesEvent;
import com.ayoshiko.productivebeesgenesis.resource.ResourceContent;
import com.ayoshiko.productivebeesgenesis.resource.ResourceKey;
import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeOutput;
import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeType;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import com.moakiee.ae2lt.api.AE2LTCapabilities;
import com.moakiee.ae2lt.api.lightning.ILightningEnergyHandler;
import com.moakiee.ae2lt.api.lightning.LightningTier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;

/** 可选 AE2LT 原生能力注册；不复用机器运行电池。 */
public final class ResourceLightningIntegration {
    private ResourceLightningIntegration() {}

    public static boolean canReceive(ServerLevel level, BlockPos pos, Direction side, ResourceKey key) {
        var receiver = receiver(level, pos, side, key);
        return receiver != null && receiver.simulate(1) == 1;
    }

    public static ResourceNativeOutput.Receiver receiver(ServerLevel level, BlockPos pos, Direction side, ResourceKey key) {
        LightningTier tier;
        if (ResourceTypes.HIGH_VOLTAGE.equals(key)) tier = LightningTier.HIGH_VOLTAGE;
        else if (ResourceTypes.EXTREME_HIGH_VOLTAGE.equals(key)) tier = LightningTier.EXTREME_HIGH_VOLTAGE;
        else return null;

        var target = LoadedBlockEntities.get(level, pos);
        if (target == null) return null;
        var capability = AE2LTCapabilities.LIGHTNING_ENERGY_BLOCK;
        var view = target.getCapability(capability, side);
        var handler = view.orElse(null);
        if (handler == null || !handler.canInsert(tier) || !view.isPresent()) return null;
        return new ResourceNativeOutput.Receiver() {
            @Override public long simulate(long maximum) { return insert(maximum, true); }
            @Override public long execute(long amount) { return insert(amount, false); }

            private long insert(long amount, boolean simulate) {
                validate();
                if (amount <= 0 || !handler.canInsert(tier)) return 0;
                if (!view.isPresent()) throw new IllegalStateException("Lightning receiver changed");
                long accepted = handler.insert(tier, amount, simulate);
                validate();
                return ResourceNativeOutput.checked(accepted, amount);
            }

            @Override
            public void validate() {
                // AE2LT 的收集器每次查询都会新建处理器。原始 LazyOptional 一旦撤销，
                // 即使该面重新发放了同一处理器也不能沿用旧请求。
                if (LoadedBlockEntities.get(level, target.getBlockPos()) != target
                        || !target.getCapability(capability, side).isPresent() || !view.isPresent()) {
                    throw new IllegalStateException("Lightning receiver changed");
                }
            }
        };
    }

    public static void register(RegisterCapabilitiesEvent event) {
        ResourceContent.registerHostCapability(event, AE2LTCapabilities.LIGHTNING_ENERGY_BLOCK, (tile, side) -> {
            var output = tile.sided(side);
            return output.outputAllowed(ResourceNativeType.LIGHTNING)
                    ? (ILightningEnergyHandler) output.lightningCapability() : null;
        });
    }
}
