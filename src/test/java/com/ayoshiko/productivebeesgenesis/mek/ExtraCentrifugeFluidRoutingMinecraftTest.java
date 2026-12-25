package com.ayoshiko.productivebeesgenesis.mek;

import com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankHolder;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Tag("minecraft")
class ExtraCentrifugeFluidRoutingMinecraftTest {
    private final AtomicLong tick = new AtomicLong(7);
    private final Level level = mock(Level.class);
    private final MultiFluidTankHolder holder = new MultiFluidTankHolder(2, 100, null, 1, tick::get);
    private final MultiFluidTankHostDelegate host = new MultiFluidTankHostDelegate(() -> level);

    ExtraCentrifugeFluidRoutingMinecraftTest() {
        when(level.getGameTime()).thenAnswer(call -> tick.get());
        host.setFluidOutputHolder(holder);
        host.setFluidOutputTank(holder.getPrimaryTank());
        host.beginServerProcessingPass();
    }

    @Test
    void collidingComponentHashesStayDistinctAcrossSaveAndDrain() {
        var first = new FluidStack(Fluids.WATER, 31);
        var second = new FluidStack(Fluids.WATER, 47);
        first.set(DataComponents.CUSTOM_NAME, Component.literal("Aa"));
        second.set(DataComponents.CUSTOM_NAME, Component.literal("BB"));
        assertEquals(first.getComponents().hashCode(), second.getComponents().hashCode());
        assertFalse(FluidStack.isSameFluidSameComponents(first, second));

        host.reserveFluidOutputType(first);
        host.reserveFluidOutputType(second);
        var firstTank = host.fluidOutputTankForInsert(first);
        var secondTank = host.fluidOutputTankForInsert(second);
        assertNotNull(firstTank);
        assertNotNull(secondTank);
        assertNotSame(firstTank, secondTank);
        assertTrue(firstTank.insert(first, Action.EXECUTE, AutomationType.INTERNAL).isEmpty());
        assertTrue(secondTank.insert(second, Action.EXECUTE, AutomationType.INTERNAL).isEmpty());

        var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        var saved = new CompoundTag();
        holder.writeToNBT(saved, registries);
        var restored = new MultiFluidTankHolder(2, 100, null, 1, tick::get);
        restored.readFromNBT(saved, registries);
        var restoredFirst = restored.getTankForInsert(first);
        var restoredSecond = restored.getTankForInsert(second);
        assertNotNull(restoredFirst);
        assertNotNull(restoredSecond);
        assertTrue(FluidStack.matches(first, restoredFirst.getFluid()));
        assertTrue(FluidStack.matches(second, restoredSecond.getFluid()));
        assertTrue(FluidStack.matches(first, restoredFirst.drain(first, FluidAction.EXECUTE)));
        tick.incrementAndGet();
        restored.beginServerProcessingPass();
        assertSame(restoredFirst, restored.getTankForInsert(new FluidStack(Fluids.WATER, 1)));
        assertTrue(FluidStack.matches(second, restoredSecond.getFluid()));
    }

    @Test
    void emptyReservationsFromReplacedCombsDoNotStrandTheNextFluid() {
        var next = new FluidStack(Fluids.WATER, 50);
        next.set(DataComponents.CUSTOM_NAME, Component.literal("new comb"));
        host.reserveFluidOutputType(new FluidStack(Fluids.WATER, 25));
        host.reserveFluidOutputType(new FluidStack(Fluids.LAVA, 25));
        assertEquals(0, holder.getEmptyTankCount());
        assertTrue(holder.getTanks(null).stream().allMatch(tank -> tank.isEmpty()));

        host.beginServerProcessingPass();
        assertNull(host.fluidOutputTankForInsert(next), "same-tick reservations belong to active lanes");
        tick.addAndGet(137); // No exact multiple-of-100 tick, AE push, or replacement block.
        host.beginServerProcessingPass();
        host.reserveFluidOutputType(next);
        var route = host.fluidOutputTankForInsert(next);
        assertNotNull(route);
        assertTrue(route.insert(next, Action.EXECUTE, AutomationType.INTERNAL).isEmpty());
        assertTrue(FluidStack.matches(next, route.getFluid()));
    }

    @Test
    void realSidedDrainReleasesOnlyEmptyRoutesNotSimulationsOrPartiallyFilledTanks() {
        var water = new FluidStack(Fluids.WATER, 100);
        var lava = new FluidStack(Fluids.LAVA, 100);
        var next = new FluidStack(Fluids.WATER, 40);
        next.set(DataComponents.CUSTOM_NAME, Component.literal("different components"));
        var waterTank = host.fluidOutputTankForInsert(water);
        var lavaTank = host.fluidOutputTankForInsert(lava);
        assertNotNull(waterTank);
        assertNotNull(lavaTank);
        assertTrue(waterTank.insert(water, Action.EXECUTE, AutomationType.INTERNAL).isEmpty());
        assertTrue(lavaTank.insert(lava, Action.EXECUTE, AutomationType.INTERNAL).isEmpty());
        var side = holder.getTanks(Direction.UP);
        assertTrue(side.contains(waterTank));
        assertTrue(side.contains(lavaTank));
        assertTrue(FluidStack.matches(lava, lavaTank.drain(lava, FluidAction.SIMULATE)));
        assertEquals(65, waterTank.drain(65, FluidAction.EXECUTE).getAmount());

        tick.addAndGet(100);
        host.beginServerProcessingPass();
        assertNull(host.fluidOutputTankForInsert(next), "neither simulated nor partial drains free a type");
        assertEquals(100, lavaTank.getFluidAmount());
        assertEquals(35, waterTank.getFluidAmount());
        assertTrue(FluidStack.matches(lava, lavaTank.drain(lava, FluidAction.EXECUTE)));

        tick.addAndGet(103);
        host.beginServerProcessingPass();
        var route = host.fluidOutputTankForInsert(next);
        assertSame(lavaTank, route);
        assertTrue(route.insert(next, Action.EXECUTE, AutomationType.INTERNAL).isEmpty());
        assertTrue(FluidStack.matches(next, route.getFluid()));
        assertEquals(35, waterTank.getFluidAmount());
        assertTrue(waterTank.getFluid().is(Fluids.WATER));
        assertEquals(2, host.getFluidOutputTankCount());
    }
}
