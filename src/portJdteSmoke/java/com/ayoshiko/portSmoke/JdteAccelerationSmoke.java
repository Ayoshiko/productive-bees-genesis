package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.mek.AbstractMekCentrifugeFactory;
import com.ayoshiko.productivebeesgenesis.mek.TickAccelTracker;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.util.ForgeEnergyUnits;
import com.direwolf20.justdirethings.setup.Config;
import com.direwolf20.justdirethings.setup.Registration;
import com.google.gson.JsonArray;
import com.jdte.common.blockentities.CoalescedAcceleratedMachine;
import com.jdte.common.blockentities.ExtendedTimeAccelerationManager;
import com.jdte.common.blockentities.ExtendedTimeAcceleratorBE;
import com.jdte.setup.JDTEBlocks;
import com.jdte.setup.JDTEConfig;
import cy.jdkdigital.productivebees.common.recipe.CentrifugeRecipe;
import cy.jdkdigital.productivebees.init.ModFluids;
import mekanism.common.tile.interfaces.IRedstoneControl.RedstoneControl;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;

import java.util.function.BooleanSupplier;

import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** Real JDTE 0.6.5.4 scheduler, two paid sources, and a single PB 12 iron comb. */
final class JdteAccelerationSmoke implements BooleanSupplier {
    private static final int PRIMARY = 120;
    private static final int SECONDARY = 17;
    private static final int TIME = 10;
    private static final int WORK = 300;
    private static final ResourceLocation RECIPE = ResourceLocation.parse("productivebees:centrifuge/raw_materials/honeycomb_iron");
    private final ServerLevel level;
    private final BlockPos pos;
    private final JsonArray checks;
    private TileEntityMekCentrifuge warmup;
    private TileEntityMekCentrifuge target;
    private CoalescedAcceleratedMachine coalesced;
    private TickAccelTracker tracker;
    private ExtendedTimeAcceleratorBE primary;
    private ExtendedTimeAcceleratorBE secondary;
    private ItemStack comb;
    private long initialEnergy;
    private long cost;
    private long started;
    private int ticks;

    static BooleanSupplier start(ServerLevel level, BlockPos pos, JsonArray checks) {
        return new JdteAccelerationSmoke(level, pos.immutable(), checks);
    }

    private JdteAccelerationSmoke(ServerLevel level, BlockPos pos, JsonArray checks) {
        this.level = level;
        this.pos = pos;
        this.checks = checks;
    }

    @Override public boolean getAsBoolean() {
        check(++ticks <= 200, "JDTE acceleration test chunk did not start ticking at " + pos);
        if (target == null) {
            // A fresh forced chunk can report entity ticking before its block tickers have started.
            // Observe an idle machine in the same chunk before starting the seven-tick contract.
            if (warmup == null) {
                var location = pos.above(3);
                check(level.isEmptyBlock(location) && level.setBlockAndUpdate(location,
                        ModBlocks.MEK_CENTRIFUGE.get().defaultBlockState()), "Cannot place JDTE ticker witness");
                warmup = (TileEntityMekCentrifuge) level.getBlockEntity(location);
                return false;
            }
            int calls = warmup.productivebeesgenesis$getTickAccelTracker().getRawCallCount();
            if (calls == 0) return false;
            check(calls == 1 && level.removeBlock(warmup.getBlockPos(), false) && warmup.isRemoved(),
                    "Unexpected JDTE ticker witness state, calls=" + calls);
            started = level.getGameTime();
            firstFrame();
            return false;
        }
        int elapsed = Math.toIntExact(level.getGameTime() - started);
        check(tracker.getRawCallCount() == 1, "Expected one real JDTE target ticker at +" + elapsed
                + ", calls=" + tracker.getRawCallCount() + ", bank=" + tracker.getPendingVirtualTicks()
                + ", spent=" + (initialEnergy - energy()) + ", ticking=" + level.isPositionEntityTicking(pos));
        switch (elapsed) {
            case 1 -> {
                // Five late virtual ticks plus the next ordinary block tick.
                verifyWork(143);
                check(tracker.getPendingVirtualTicks() == 0, "Late JDTE credit remained after the next ticker");
                target.setControlType(RedstoneControl.HIGH);
                check(!target.isPowered() && !target.canFunction(), "JDTE target did not pause on high redstone control");
                supply(primary);
                ExtendedTimeAccelerationManager.submit(primary);
                settle();
                verifySource(primary, 2);
                verifyWork(143);
                check(tracker.getPendingVirtualTicks() == PRIMARY, "Second JDTE flush consumed the current tick twice");
            }
            case 2 -> {
                verifyWork(143);
                check(tracker.getPendingVirtualTicks() == 0, "Paused acceleration leaked into the next paid batch");
                supply(secondary);
                ExtendedTimeAccelerationManager.submit(secondary);
                check(level.removeBlock(secondary.getBlockPos(), false) && secondary.isRemoved(), "JDTE source was not removed");
                settle();
                check(tracker.getPendingVirtualTicks() == 0, "A detached JDTE source still accelerated the target");
                verifyWork(143);
                checks.add("JDTE redstone pause preserved paid work and battery, and a submitted accelerator removed before settlement added no ticks");
                target.setControlType(RedstoneControl.DISABLED);
                check(target.canFunction(), "JDTE target stayed paused after resuming");
                // JDTE submits even empty sources, then tests their charge during its END listener.
                // Fund both natural frames now so the relative order of the two mod listeners cannot
                // turn a mid-test refill into an early settlement of an already submitted source.
                int twoFrames = 2 * primary.getStandardEnergyCost();
                check(primary.getEnergyStored() == 0 && primary.insertEnergy(twoFrames, false) == twoFrames,
                        "JDTE accelerator did not accept two natural frames");
            }
            case 3 -> verifyNaturalTick(144, 2);
            case 4 -> verifyNaturalTick(265, 3);
            case 5 -> {
                verifySource(primary, 4);
                verifyWork(WORK);
                check(tracker.getPendingVirtualTicks() == 0, "JDTE left duplicate work after completing one comb");
                checks.add("JDTE natural accelerator tickers and END events completed one iron comb for 50 mB honey and exactly "
                        + (cost * WORK) + " machine FE, with four paid 120-tick batches consuming 48000 FE and 2 mB time");
            }
            case 6 -> {
                verifyWork(WORK);
                supply(primary);
                ExtendedTimeAccelerationManager.submit(primary);
                check(level.removeBlock(pos, false) && target.isRemoved(), "JDTE target was not removed");
                settle();
                check(primary.getEnergyStored() == PRIMARY * 100 && primary.getFluidTank().getFluidAmount() == TIME - 2
                                && tracker.getPendingVirtualTicks() == 0,
                        "JDTE charged an accelerator or queued work for a removed target");
                check(level.removeBlock(primary.getBlockPos(), false), "Could not remove JDTE test accelerator");
                checks.add("JDTE discarded a removed target without charging time or FE and did not replay completed work");
                return true;
            }
            default -> throw new AssertionError("Missed JDTE acceleration tick at " + elapsed);
        }
        return false;
    }

    private void firstFrame() {
        check(Config.TIME_WAND_FE_COST.get() == 100 && Config.TIME_WAND_FLUID_COST.get() == 0.5
                        && JDTEConfig.COMMON.timeAcceleratorFluidCostMultiplier.get() == 1.0
                        && JDTEConfig.COMMON.timeAcceleratorExecutionBatchSize.get() == 64,
                "JDTE acceleration fixture requires the JDT/JDTE default cost and batch settings");
        check(level.isEmptyBlock(pos) && level.setBlockAndUpdate(pos, ModBlocks.MEK_CENTRIFUGE.get().defaultBlockState()),
                "Failed to place JDTE target at " + pos);
        target = (TileEntityMekCentrifuge) level.getBlockEntity(pos);
        check(target instanceof CoalescedAcceleratedMachine
                        && CoalescedAcceleratedMachine.class.isAssignableFrom(AbstractMekCentrifugeFactory.class)
                        && CoalescedAcceleratedMachine.class.isAssignableFrom(TileEntityMekApiary.class),
                "Registered JDTE coalescing interface missing from Genesis machines");
        coalesced = (CoalescedAcceleratedMachine) target;
        tracker = target.productivebeesgenesis$getTickAccelTracker();
        var recipe = (CentrifugeRecipe) level.getRecipeManager().byKey(RECIPE).orElseThrow();
        comb = recipe.ingredient.getItems()[0].copy();
        check(comb.getCount() == 1 && recipe.ingredient.test(comb) && target.containsRecipe(comb)
                        && target.getTicksForBase(recipe.getProcessingTime()) == WORK,
                "JDTE test requires a default 300-tick PB iron comb recipe");
        target.inputSlot(0).setStack(comb.copy());
        check(PortSmoke.receiveEnergy(target) > 0, "JDTE centrifuge rejected Forge energy");
        initialEnergy = energy();
        cost = ForgeEnergyUnits.toFe(target.energyContainer().getEnergyPerTick());
        check(cost > 0 && initialEnergy >= WORK * cost, "Insufficient charge to verify a paid JDTE batch");
        primary = placeAccelerator(1, PRIMARY);
        secondary = placeAccelerator(2, SECONDARY);
        supply(primary);
        fillTime(secondary);
        ExtendedTimeAccelerationManager.submit(primary);
        ExtendedTimeAccelerationManager.submit(secondary);
        settle();
        verifyWork(0);
        check(primary.getEnergyStored() == PRIMARY * 100 && primary.getFluidTank().isEmpty()
                        && secondary.getEnergyStored() == 0 && secondary.getFluidTank().getFluidAmount() == TIME
                        && tracker.getPendingVirtualTicks() == 0,
                "JDTE combined funding from different sources, charged an unfunded frame or advanced work");
        fillTime(primary);
        supply(secondary);
        // The manager must deduplicate the first source and split 137 ticks over three 64-tick passes.
        ExtendedTimeAccelerationManager.submit(primary);
        ExtendedTimeAccelerationManager.submit(primary);
        ExtendedTimeAccelerationManager.submit(secondary);
        verifyWork(0);
        settle();
        verifySource(primary, 1);
        verifySource(secondary, 1);
        verifyWork(PRIMARY + SECONDARY);
        check(tracker.getRawCallCount() == 0 && tracker.getPendingVirtualTicks() == 0,
                "JDTE did not merge the three passes into one flush before the first real tick");
        coalesced.accumulateAcceleratedTicks(2);
        coalesced.accumulateAcceleratedTicks(3);
        coalesced.flushAcceleratedTicks();
        coalesced.flushAcceleratedTicks();
        verifyWork(PRIMARY + SECONDARY);
        check(tracker.getPendingVirtualTicks() == 5 && tracker.getRawCallCount() == 0,
                "A duplicate JDTE flush lost or double-spent a late contribution");
        checks.add("JDTE manager merged two real accelerators across three batches into one 137-tick payment and deferred five late ticks exactly once");
    }

    private ExtendedTimeAcceleratorBE placeAccelerator(int height, int multiplier) {
        var location = pos.above(height);
        check(level.isEmptyBlock(location) && level.setBlockAndUpdate(location,
                JDTEBlocks.EXTENDED_TIME_ACCELERATOR.get().defaultBlockState()), "Failed to place JDTE source at " + location);
        var accelerator = (ExtendedTimeAcceleratorBE) level.getBlockEntity(location);
        accelerator.setAreaSettings(0, 0, 0, 0, -height, 0, false);
        accelerator.getFilterData().allowlist = false;
        accelerator.setMultiplier(multiplier);
        check(accelerator.getAABB(location).equals(new AABB(pos)) && accelerator.getEffectiveMultiplier() == multiplier
                        && accelerator.getStandardEnergyCost() == multiplier * 100,
                "Unexpected JDTE effective target area, multiplier or FE cost");
        return accelerator;
    }

    private static void fillTime(ExtendedTimeAcceleratorBE source) {
        check(source.getFluidTank().fill(new FluidStack(Registration.TIME_FLUID_SOURCE.get(), TIME),
                IFluidHandler.FluidAction.EXECUTE) == TIME, "JDTE accelerator rejected time fluid");
    }

    private static void supply(ExtendedTimeAcceleratorBE source) {
        int amount = source.getStandardEnergyCost();
        check(source.getEnergyStored() == 0 && source.insertEnergy(amount, false) == amount,
                "JDTE accelerator did not accept exactly one paid frame");
    }

    private static void verifySource(ExtendedTimeAcceleratorBE source, int frames) {
        verifySource(source, frames, 0);
    }

    private void verifyNaturalTick(int paidTicks, int previousFrames) {
        verifyWork(paidTicks);
        // Depending on listener order the manager has either just submitted one full frame to the
        // bank, or will do so later in this END event. The energy and fluid receipts must agree.
        long bank = tracker.getPendingVirtualTicks();
        check(bank == 0 || bank == PRIMARY, "Unexpected natural JDTE tick contribution: " + bank);
        int frames = previousFrames + Math.toIntExact(bank / PRIMARY);
        verifySource(primary, frames, (4 - frames) * primary.getStandardEnergyCost());
    }

    private static void verifySource(ExtendedTimeAcceleratorBE source, int frames, int expectedEnergy) {
        double consumed = (double) frames * source.getEffectiveMultiplier() / 240;
        double remainder = source.saveWithFullMetadata().getDouble("pendingFluidCost");
        check(source.getEnergyStored() == expectedEnergy && source.getFluidTank().getFluidAmount() == TIME - (int) consumed
                        && Math.abs(remainder - (consumed - (int) consumed)) < 1e-10,
                "JDTE source payment mismatch at " + source.getBlockPos() + " after " + frames + " frame(s): "
                        + source.getEnergyStored() + " FE, " + source.getFluidTank().getFluidAmount() + " mB, " + remainder);
    }

    private void settle() {
        ExtendedTimeAccelerationManager.onServerTickPost(new TickEvent.ServerTickEvent(
                TickEvent.Phase.END, () -> true, level.getServer()));
    }

    private long energy() {
        return ForgeEnergyUnits.toFe(target.energyContainer().getEnergy());
    }

    private void verifyWork(int paidTicks) {
        var saved = target.saveWithFullMetadata();
        var progress = saved.getIntArray("productivebeesgenesis_pb_progress");
        boolean complete = paidTicks == WORK;
        var honey = target.fluidOutputTank().getFluid();
        check(progress.length == 1 && progress[0] == (complete ? 0 : paidTicks)
                        && initialEnergy - energy() == cost * paidTicks
                        && (complete ? target.inputSlot(0).isEmpty() : ItemStack.matches(comb, target.inputSlot(0).getStack()))
                        && (complete ? honey.isFluidStackIdentical(new FluidStack(ModFluids.HONEY.get(), 50)) : honey.isEmpty()),
                "Expected " + paidTicks + " paid JDTE ticks at +" + (level.getGameTime() - started)
                        + ", progress=" + java.util.Arrays.toString(progress) + ", consumed=" + (initialEnergy - energy())
                        + ", FE/t=" + cost + ", bank=" + tracker.getPendingVirtualTicks() + ", honey=" + honey.getAmount());
    }
}
