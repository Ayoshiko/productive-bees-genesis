package example.resourcebees;

import com.ayoshiko.productivebeesgenesis.api.resource.RegisterResourceHostsEvent;
import com.ayoshiko.productivebeesgenesis.api.resource.RegisterResourceRecipesEvent;
import com.ayoshiko.productivebeesgenesis.api.resource.ResourceHostAdapter;
import com.ayoshiko.productivebeesgenesis.api.resource.ResourceHostApi;
import com.ayoshiko.productivebeesgenesis.resource.ResourceCentrifugeRecipe;
import com.ayoshiko.productivebeesgenesis.resource.ResourceKey;
import com.ayoshiko.productivebeesgenesis.resource.ResourceProductionRecipe.Output;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import mekanism.api.Action;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.gas.GasStack;
import mekanism.api.chemical.gas.IGasHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;
import java.util.Objects;

/**
 * Forge 1.20.1 example. Subscribe the registration methods to MinecraftForge.EVENT_BUS.
 * The consuming mod owns its block, BlockEntityType and validated, server-side input transfer.
 * A dedicated bee ID keeps these outputs separate from the example pack's honeycomb route.
 */
public final class ResourceBeeApiExample {
    public static final ResourceLocation BEE = ResourceLocation.parse("example_api:hydrogen");
    public static final ResourceLocation HYDROGEN = ResourceLocation.parse("mekanism:hydrogen");

    private ResourceBeeApiExample() {}

    public static void registerRecipe(RegisterResourceRecipesEvent event) {
        event.register(ResourceLocation.parse("example_api:production"), BEE, List.of(new Output(HYDROGEN, 100, 1)));
    }

    /** Supply the actual AEKey's getType().getId(), getId() and toTag() from your optional AE2 class. */
    public static void registerCustomAeKey(RegisterResourceRecipesEvent event, ResourceLocation type,
            ResourceLocation id, CompoundTag data) {
        var key = ResourceKey.aeKey(type, id, data);
        event.register(ResourceLocation.parse("example_api:custom_resource"), ResourceLocation.parse("example_api:ae_key"),
                List.of(new Output(key, 1000, 1)));
    }

    /** Needs the ordinary PB recipe for this same comb. A datapack with the same ID takes precedence. */
    public static void registerCombinedCentrifuge(RegisterResourceRecipesEvent event) {
        event.registerCentrifuging(ResourceLocation.parse("example:combined_centrifuging"),
                new ResourceCentrifugeRecipe(ResourceLocation.parse("example:combined"),
                        List.of(new Output(ResourceTypes.FE, 1000, 1)), 20, true));
    }

    public static void registerHost(RegisterResourceHostsEvent event, BlockEntityType<?> type) {
        event.register(type, new ResourceHostAdapter() {
            @Override public boolean ready(BlockEntity host) { return host instanceof Producer; }
            @Override public boolean canAccess(ServerPlayer player, BlockEntity host) {
                // Add your mod's access rules here. The API also checks distance and account ownership.
                return host instanceof Producer;
            }
            @Override public boolean hasLiveWork(BlockEntity host) { return ((Producer) host).credits > 0; }
            @Override public long capacity(BlockEntity host) { return 1000; }
        });
    }

    /**
     * Acquire the current adjacent gas capability on the server thread. Never report a receiver exception
     * as zero accepted. Genesis retains an uncertain transfer for manual reconciliation.
     */
    public static long exportHydrogen(Producer host, IGasHandler receiver, long maximum) {
        Objects.requireNonNull(receiver);
        var gas = Objects.requireNonNull(MekanismAPI.gasRegistry().getValue(HYDROGEN), "Missing hydrogen");
        return ResourceHostApi.transfer(host, ResourceKey.chemical(HYDROGEN), maximum, offer -> {
            var stack = new GasStack(gas, offer.amount());
            var remainder = Objects.requireNonNull(receiver.insertChemical(stack, Action.EXECUTE));
            long left = remainder.getAmount();
            if (left < 0 || left > offer.amount() || (!remainder.isEmpty() && remainder.getType() != gas)) {
                throw new IllegalStateException("Receiver returned an invalid gas remainder");
            }
            return offer.amount() - left;
        });
    }

    /** A consuming mod can use the same pattern in an existing block entity. */
    public static class Producer extends BlockEntity {
        private int credits;
        private long nextOperation;

        public Producer(BlockEntityType<?> type, BlockPos pos, BlockState state) { super(type, pos, state); }

        /** Call only after validating and accepting the input on the server. */
        public void supply(int amount) {
            if (!(level instanceof ServerLevel server) || !server.getServer().isSameThread() || amount <= 0) {
                throw new IllegalStateException("Positive server input required");
            }
            credits = Math.addExact(credits, amount);
            setChanged();
        }

        public int credits() { return credits; }
        public long nextOperation() { return nextOperation; }

        public boolean finishOneCycle() {
            if (credits == 0) return false;
            long operation = nextOperation;
            long next = Math.incrementExact(operation);
            int before = credits;
            var context = new CompoundTag();
            context.putLong("operation", operation);
            context.putInt("credits_before", before);
            try (var reservation = ResourceHostApi.reserve(this, BEE, 1, 1, 0, context).orElse(null)) {
                if (reservation == null) return false;
                reservation.execute(() -> {
                    if (nextOperation != operation || credits != before) {
                        throw new IllegalStateException("Operation already committed or input changed");
                    }
                    credits--;
                    nextOperation = next;
                });
                return true;
            }
        }

        @Override protected void saveAdditional(CompoundTag tag) {
            super.saveAdditional(tag);
            tag.putInt("credits", credits);
            tag.putLong("next_operation", nextOperation);
        }

        @Override public void load(CompoundTag tag) {
            super.load(tag);
            credits = tag.getInt("credits");
            nextOperation = tag.getLong("next_operation");
            if (credits < 0 || nextOperation < 0) throw new IllegalArgumentException("Invalid example producer state");
        }
    }
}
