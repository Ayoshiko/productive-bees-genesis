package com.ayoshiko.productivebeesgenesis.mixin.jdte;

import com.ayoshiko.productivebeesgenesis.MyriadCreationsEventHandler;
import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.ayoshiko.productivebeesgenesis.api.resource.ResourceHostApi;
import com.ayoshiko.productivebeesgenesis.port.ForgeJdteAccess;
import com.ayoshiko.productivebeesgenesis.resource.JdteResourceIntegration;
import com.ayoshiko.productivebeesgenesis.resource.PbLocalOutputPlan;
import com.ayoshiko.productivebeesgenesis.resource.PbMixedProduction;
import com.ayoshiko.productivebeesgenesis.resource.ResourceHiveHost;
import com.ayoshiko.productivebeesgenesis.resource.ResourceRuntime;
import cy.jdkdigital.productivebees.common.entity.bee.ConfigurableBee;
import cy.jdkdigital.productivebees.util.BeeAttributes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.animal.Bee;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.ItemStackHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.function.Supplier;
import java.util.stream.IntStream;

/** JDTE 推进资格与进度。只有资源配方在原生完成边界上合并结算库存、费用和账户。 */
@Pseudo
@Mixin(targets = "com.jdte.common.blockentities.BioFactoryBE", remap = false)
public abstract class JdteBioFactoryResourceMixin implements JdteResourceIntegration.Host {
    @Shadow private Bee cachedBee;
    @Shadow private ItemStack cachedSpecimen;
    @Shadow private int progress;
    @Shadow private void clearRecipeCache() { throw new AssertionError(); }
    @Shadow private int getCurrentProcessTicks() { throw new AssertionError(); }
    @Shadow private int getEffectiveTimeFluidCost() { throw new AssertionError(); }
    @Shadow private int getEffectiveLifeFluidCost() { throw new AssertionError(); }
    @Shadow private int getProcessFluidCost() { throw new AssertionError(); }
    @Shadow private List<ItemStack> getInputStacks() { throw new AssertionError(); }
    @Shadow private boolean inputsMatchCache(List<ItemStack> inputs) { throw new AssertionError(); }
    @Shadow public abstract ItemStackHandler getMachineHandler();
    @Shadow public abstract int getStandardEnergyCost();
    @Shadow public abstract int getActiveOutputSlots();
    @Shadow public abstract double getProductivityMultiplier();
    @Unique private long productivebeesgenesis$revision = Long.MIN_VALUE;
    @Unique private long productivebeesgenesis$failedRevision = Long.MIN_VALUE;

    @Override
    public boolean productivebeesgenesis$hasLiveResourceWork() {
        return progress > 0 || !getMachineHandler().getStackInSlot(0).isEmpty();
    }

    @Override
    public boolean productivebeesgenesis$canAccessResources(ServerPlayer player) {
        var owner = ForgeJdteAccess.forFactory(getClass()).owner(this);
        return owner == null || owner.equals(player.getUUID()) || player.hasPermissions(2);
    }

    @Inject(method = "resolveRecipe()Z", at = @At("HEAD"), require = 1)
    private void productivebeesgenesis$reload(CallbackInfoReturnable<Boolean> ci) {
        long revision = ProductiveBeesGenesis.RECIPE_VERSION.get();
        if (revision != productivebeesgenesis$revision) {
            productivebeesgenesis$revision = revision;
            clearRecipeCache();
        }
    }

    @Inject(method = "completeCycle()V", at = @At("HEAD"), cancellable = true, require = 1)
    private void productivebeesgenesis$complete(CallbackInfo ci) {
        BlockEntity host = (BlockEntity) (Object) this;
        if (!(host.getLevel() instanceof ServerLevel level) || !(cachedBee instanceof ConfigurableBee bee)) return;
        long revision = ProductiveBeesGenesis.RECIPE_VERSION.get();
        try {
            var access = ForgeJdteAccess.forFactory(getClass());
            if (access.hasRecipe(this)) return;
            if (ResourceRuntime.reloadInProgress(level.getServer())) {
                ci.cancel();
                return;
            }
            var type = new ResourceLocation(bee.getBeeType());
            var spec = ResourceRuntime.pbCatalog(level).get(type);
            if (spec == null) return;
            ci.cancel();
            if (productivebeesgenesis$failedRevision == revision || ResourceRuntime.reloadBlocked(level.getServer())) return;
            var state = ResourceHiveHost.existing(host);
            if (state == null || state.reference() == null) return;
            if (!spec.validForJdte() || MyriadCreationsEventHandler.isMyriadCreationsBeeType(type)) {
                state.status(spec.validForJdte() || spec.containerFlower() ? "unsupported_bee" : spec.problem());
                return;
            }
            // tickServer 已且只应读取一次 isActiveRedstone()，再次调用会吃掉 PULSE 模式的本次授权。
            var inventory = getMachineHandler();
            var inputs = getInputStacks();
            if (progress < getCurrentProcessTicks() || !inputsMatchCache(inputs)
                    || !ItemStack.matches(cachedSpecimen, inventory.getStackInSlot(0))) return;
            var account = state.account(host);
            if (!account.canExtract(state.reference())) return;
            boolean creative = access.creative(this);
            int energy = creative ? 0 : access.energyCost(this, getStandardEnergyCost());
            if (!creative && !access.hasPower(this, energy)) return;
            var time = access.time(this).getFluidInTank(0).copy();
            var life = access.life(this).getFluidInTank(0).copy();
            var process = access.process(this).getFluidInTank(0).copy();
            int processCost = creative ? 0 : getProcessFluidCost();
            if (process.getAmount() < processCost) return;
            int timeCost = getEffectiveTimeFluidCost();
            int lifeCost = getEffectiveLifeFluidCost();
            boolean lifeBoost = creative || life.getAmount() >= lifeCost;
            int debitTime = !creative && time.getAmount() >= timeCost ? timeCost : 0;
            int debitLife = !creative && lifeBoost ? lifeCost : 0;
            double rolls = getProductivityMultiplier() * (lifeBoost ? access.lifeMultiplier() : 1.0);
            Integer productivity = bee.getAttributeValue(BeeAttributes.PRODUCTIVITY);
            int gene = productivity == null ? 0 : productivity;
            Supplier<int[]> slots = () -> IntStream.range(2, 2 + getActiveOutputSlots()).toArray();
            var mixed = spec.mixed() ? new PbMixedProduction(spec.nativeItems(), rolls, gene,
                    access.blockOutput(this), false) : null;
            // 不允许因满槽反复抽样，直到抽到能放下的低产量结果。
            if (mixed != null && PbLocalOutputPlan.prepare(inventory, slots, mixed.maximum()) == null) {
                state.status("mixed_item_output_full");
                return;
            }

            var specimen = cachedSpecimen.copy();
            int paidProgress = progress;
            int energyBefore = access.stored(this);
            var context = new CompoundTag();
            context.putString("integration", "jdte:bio_factory/forge-1.20.1");
            context.put("specimen", specimen.save(new CompoundTag()));
            context.putInt("progress", paidProgress);
            context.putInt("energy", energy);
            context.putInt("energy_before", energyBefore);
            context.putInt("time", debitTime);
            context.putInt("life", debitLife);
            context.putInt("process", processCost);
            context.put("time_fluid_before", time.writeToNBT(new CompoundTag()));
            context.put("life_fluid_before", life.writeToNBT(new CompoundTag()));
            context.put("process_fluid_before", process.writeToNBT(new CompoundTag()));
            var savedInputs = new ListTag();
            for (var input : inputs) savedInputs.add(input.save(new CompoundTag()));
            context.put("inputs", savedInputs);
            var output = new PbLocalOutputPlan[1];
            var reservation = ResourceHostApi.reservePrepared(host, type, 1, rolls, gene, sample -> {
                if (mixed != null) {
                    long seed = level.random.nextLong();
                    output[0] = PbLocalOutputPlan.prepare(inventory, slots, mixed.sample(sample.rolls(), seed));
                    if (output[0] == null) return null;
                    context.put("local_output", output[0].context(level.registryAccess()));
                    context.putLong("item_seed", seed);
                    context.putLong("sampled_rolls", sample.rolls());
                }
                return context;
            });
            if (reservation.isEmpty()) return;
            Runnable validate = () -> {
                if (state.account(host) != account || progress != paidProgress || getMachineHandler() != inventory
                        || cachedBee != bee || access.hasRecipe(this) || !inputsMatchCache(getInputStacks())
                        || !ItemStack.matches(specimen, cachedSpecimen) || !ItemStack.matches(specimen, inventory.getStackInSlot(0))
                        || ProductiveBeesGenesis.RECIPE_VERSION.get() != revision) {
                    throw new IllegalStateException("JDTE resource cycle changed during settlement");
                }
            };
            try (var transaction = reservation.get()) {
                transaction.executeExact(() -> {
                    validate.run();
                    if (energy > 0 && (access.stored(this) != energyBefore || access.extract(this, energy) != energy
                            || access.stored(this) != energyBefore - energy)) {
                        throw new IllegalStateException("Incomplete JDTE energy debit");
                    }
                    validate.run();
                    productivebeesgenesis$drain(access.time(this), time, debitTime);
                    validate.run();
                    productivebeesgenesis$drain(access.life(this), life, debitLife);
                    validate.run();
                    productivebeesgenesis$drain(access.process(this), process, processCost);
                    validate.run();
                    if (output[0] != null) output[0].commit(validate);
                    progress = 0;
                    host.setChanged();
                    access.dirty(this);
                });
            }
        } catch (RuntimeException failure) {
            ci.cancel();
            if (productivebeesgenesis$failedRevision != revision) {
                productivebeesgenesis$failedRevision = revision;
                ProductiveBeesGenesis.LOGGER.error("JDTE resource cycle paused at {}", host.getBlockPos(), failure);
            }
        }
    }

    @Unique
    private static void productivebeesgenesis$drain(IFluidHandler tank, FluidStack before, int amount) {
        if (!before.isFluidStackIdentical(tank.getFluidInTank(0))) {
            throw new IllegalStateException("JDTE fluid changed before settlement");
        }
        if (amount == 0) return;
        var expected = new FluidStack(before, amount);
        var drained = tank.drain(expected.copy(), IFluidHandler.FluidAction.EXECUTE);
        var remaining = tank.getFluidInTank(0);
        if (!expected.isFluidStackIdentical(drained) || remaining.getAmount() != before.getAmount() - amount
                || !remaining.isEmpty() && !before.isFluidEqual(remaining)) {
            throw new IllegalStateException("Incomplete JDTE fluid debit");
        }
    }
}
