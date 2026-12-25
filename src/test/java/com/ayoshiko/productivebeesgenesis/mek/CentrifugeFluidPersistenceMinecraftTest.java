package com.ayoshiko.productivebeesgenesis.mek;

import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankNbtCodec;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import mekanism.api.fluid.IExtendedFluidTank;
import mekanism.common.attachments.containers.ContainerType;
import mekanism.common.attachments.containers.fluid.AttachedFluids;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.fml.config.ConfigTracker;
import net.neoforged.neoforge.fluids.FluidStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Tag("minecraft")
class CentrifugeFluidPersistenceMinecraftTest {
    private static final RegistryAccess REGISTRIES =
            RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);

    @BeforeAll
    static void config() {
        ConfigTracker.INSTANCE.loadDefaultServerConfigs();
    }

    @Test
    void normalSaveAndLegacyDuplicateRestoreExactlyOneCompleteFluidStack() {
        var source = machine();
        int amount = source.getFluidOutputTank().getCapacity() / 3;
        assertTrue(amount > 0);
        var fluid = new FluidStack(Fluids.WATER, amount);
        fluid.set(DataComponents.CUSTOM_NAME, Component.literal("preserved fluid component"));
        source.getFluidOutputTank().setStack(fluid.copy());
        assertEquals(amount, source.getFluidOutputTank().getFluidAmount());

        var saved = new CompoundTag();
        source.saveAdditional(saved, REGISTRIES);
        assertTrue(saved.contains("fluid_tanks"));
        assertFalse(saved.contains(MekCentrifugeNbtKeys.NBT_KEY_CENTRIFUGE_FLUID));
        var restored = machine();
        restored.loadAdditional(saved, REGISTRIES);
        assertFluid(fluid, restored);
        restored.loadAdditional(saved, REGISTRIES);
        assertFluid(fluid, restored);

        var legacyDuplicate = saved.copy();
        var legacy = new CompoundTag();
        legacy.put("Fluid", fluid.save(REGISTRIES));
        legacyDuplicate.put(MekCentrifugeNbtKeys.NBT_KEY_CENTRIFUGE_FLUID, legacy);
        var fromOldVersion = machine();
        fromOldVersion.loadAdditional(legacyDuplicate, REGISTRIES);
        assertFluid(fluid, fromOldVersion);
        var migrated = new CompoundTag();
        fromOldVersion.saveAdditional(migrated, REGISTRIES);
        assertFalse(migrated.contains(MekCentrifugeNbtKeys.NBT_KEY_CENTRIFUGE_FLUID));
    }

    @Test
    void legacySingleTankUpgradeRestoresCompleteFluidButMalformedCountsStayHeld() {
        var expected = new FluidStack(Fluids.WATER, 73);
        expected.set(DataComponents.CUSTOM_NAME, Component.literal("legacy upgrade fluid"));
        var entry = new CompoundTag();
        entry.put("fluidStack", expected.save(REGISTRIES));
        var entries = new net.minecraft.nbt.ListTag();
        entries.add(entry);
        var legacy = new CompoundTag();
        legacy.put("tanks", entries);
        var root = new CompoundTag();
        root.put(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS, legacy);
        var holder = new com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankHolder(
                3, 1000, () -> {}, 0, () -> 0L);
        holder.readFromNBT(root, REGISTRIES);
        assertFalse(holder.hasUnresolvedSavedData());
        assertEquals(73, holder.getPrimaryTank().getFluidAmount());
        assertTrue(FluidStack.isSameFluidSameComponents(expected, holder.getPrimaryTank().getFluid()));
        holder.readFromNBT(root, REGISTRIES);
        assertEquals(73, holder.getPrimaryTank().getFluidAmount());

        var wrongCount = legacy.copy();
        wrongCount.putString("count", "1");
        assertThrows(IllegalArgumentException.class,
                () -> com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankNbtCodec.decode(wrongCount, REGISTRIES));
        var multiple = legacy.copy();
        multiple.getList("tanks", net.minecraft.nbt.Tag.TAG_COMPOUND).add(entry.copy());
        assertThrows(IllegalArgumentException.class,
                () -> com.ayoshiko.productivebeesgenesis.mek.fluid.MultiFluidTankNbtCodec.decode(multiple, REGISTRIES));
    }

    @Test
    void emptyLegacyMultiTankRecordCannotBlockSingleModeOrEraseNativeFluid() {
        var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
        boolean previous = mode.get();
        try {
            mode.set(true);
            var multiSave = new CompoundTag();
            factory().saveAdditional(multiSave, REGISTRIES);
            var key = MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS;
            var empty = multiSave.getCompound(key);
            assertTrue(empty.contains("count"));
            mode.set(false);
            var single = factory();
            single.loadAdditional(multiSave, REGISTRIES);
            assertFalse(single.hasUnresolvedInput());
            assertTrue(single.productivebeesgenesis$canUpgradeProduction());
            var water = new FluidStack(Fluids.WATER, 117);
            water.set(DataComponents.CUSTOM_NAME, Component.literal("native fluid"));
            single.getFluidTank(0).setStack(water.copy());
            var nativeSave = new CompoundTag();
            single.saveAdditional(nativeSave, REGISTRIES);
            assertFalse(nativeSave.contains(key));
            assertTrue(nativeSave.contains("fluid_tanks"));
            nativeSave.put(key, empty.copy());
            var loaded = factory();
            loaded.loadAdditional(nativeSave, REGISTRIES);
            assertFalse(loaded.hasUnresolvedInput());
            assertTrue(FluidStack.matches(water, loaded.getFluidTank(0).getFluid()));

            var unknown = multiSave.copy();
            unknown.getCompound(key).putInt("future_field", 1);
            var held = factory();
            held.loadAdditional(unknown, REGISTRIES);
            assertTrue(held.hasUnresolvedInput());
            var preserved = new CompoundTag();
            held.saveAdditional(preserved, REGISTRIES);
            assertEquals(unknown.get(key), preserved.get(key));

            mode.set(true);
            var multi = factory();
            multi.loadAdditional(nativeSave, REGISTRIES);
            assertTrue(FluidStack.matches(water, multi.getFluidTank(0).getFluid()));
            assertSame(multi.getFluidTank(0), multi.fluidOutputTankForInsert(water));
        } finally {
            mode.set(previous);
        }
    }

    @Test
    void matchingSingleTankRetiresDuplicateBeforePartialOrCompleteExtraction() {
        var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
        boolean previous = mode.get();
        try {
            mode.set(true);
            var water = new FluidStack(Fluids.WATER, 117);
            water.set(DataComponents.CUSTOM_NAME, Component.literal("matched inventory"));
            var source = factory();
            source.getFluidTank(0).setStack(water.copy());
            var original = new CompoundTag();
            source.saveAdditional(original, REGISTRIES);
            assertTrue(original.contains("fluid_tanks"));
            assertTrue(original.contains(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS));
            var packed = pack(source);
            assertEquals(original.get("fluid_tanks"), packed.get(DataComponents.BLOCK_ENTITY_DATA).copyTag().get("fluid_tanks"));
            for (int amount : new int[]{31, water.getAmount()}) {
                mode.set(false);
                var single = factory();
                if (amount == water.getAmount()) {
                    place(single, packed);
                } else {
                    single.loadAdditional(original, REGISTRIES);
                }
                assertFalse(single.hasUnresolvedInput(), () -> "切换单罐未退役副本，提取目标=" + amount
                        + "，原生=" + original.get("fluid_tanks") + "，保管=" + single.getOrphanedMultiFluidTanksNbt()
                        + "，实际=" + single.getFluidTank(0).getFluid().saveOptional(REGISTRIES));
                assertTrue(single.productivebeesgenesis$canUpgradeProduction(), "匹配的单罐仍禁止升级");
                var extracted = single.getFluidTank(0).extract(amount, Action.EXECUTE, AutomationType.EXTERNAL);
                assertTrue(FluidStack.matches(water.copyWithAmount(amount), extracted));
                var saved = new CompoundTag();
                single.saveAdditional(saved, REGISTRIES);
                assertFalse(saved.contains(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS),
                        () -> "提取 " + amount + " 后重新写出了旧副本");
                mode.set(true);
                var multi = factory();
                multi.loadAdditional(saved, REGISTRIES);
                assertFalse(multi.hasUnresolvedInput(), () -> "提取 " + amount + " 后切回多罐被锁定，原生="
                        + saved.get("fluid_tanks"));
                assertEquals(water.getAmount(), extracted.getAmount()
                        + multi.getFluidTanks().stream().mapToInt(IExtendedFluidTank::getFluidAmount).sum());
                if (amount < water.getAmount()) {
                    assertTrue(FluidStack.isSameFluidSameComponents(water, multi.getFluidTank(0).getFluid()));
                }
            }
        } finally {
            mode.set(previous);
        }
    }

    @Test
    void verifiedSameComponentTanksMergeOnceAcrossNativeAndEvolvedSlotFormats() {
        var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
        boolean previous = mode.get();
        try {
            mode.set(true);
            var source = factory();
            int last = source.getFluidTankCount() - 1;
            var water = new FluidStack(Fluids.WATER, 1000);
            water.set(DataComponents.CUSTOM_NAME, Component.literal("same component"));
            source.getFluidTank(0).setStack(water.copy());
            source.getFluidTank(last).setStack(water.copyWithAmount(2000));
            var world = new CompoundTag();
            source.saveAdditional(world, REGISTRIES);
            var packed = pack(source);
            mode.set(false);
            for (boolean integerSlots : new boolean[]{false, true}) {
                var saved = world.copy();
                var entries = saved.getList("fluid_tanks", net.minecraft.nbt.Tag.TAG_COMPOUND);
                assertEquals(2, entries.size());
                for (int i = 0; i < entries.size(); i++) {
                    var entry = entries.getCompound(i);
                    int index = entry.getInt("tank");
                    if (integerSlots) entry.putInt("tank", index);
                    else entry.putByte("tank", (byte) index);
                }
                var single = factory();
                single.loadAdditional(saved, REGISTRIES);
                assertFalse(single.hasUnresolvedInput(), () -> "同组件库存未合并 " + entries);
                assertTrue(FluidStack.matches(water.copyWithAmount(3000), single.getFluidTank(0).getFluid()));
                var persisted = new CompoundTag();
                single.saveAdditional(persisted, REGISTRIES);
                assertFalse(persisted.contains(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS));
                var restored = factory();
                restored.loadAdditional(persisted, REGISTRIES);
                assertTrue(FluidStack.matches(water.copyWithAmount(3000), restored.getFluidTank(0).getFluid()));
            }
            var placed = factory();
            place(placed, packed);
            assertFalse(placed.hasUnresolvedInput(), "正常多罐物品首次放入单罐时被锁定");
            var drained = placed.getFluidTank(0).extract(3000, Action.EXECUTE, AutomationType.EXTERNAL);
            assertTrue(FluidStack.matches(water.copyWithAmount(3000), drained));
            assertTrue(placed.getFluidTank(0).isEmpty());

            var entries = world.getList("fluid_tanks", net.minecraft.nbt.Tag.TAG_COMPOUND);
            entries.remove(1);
            var partial = factory();
            partial.loadAdditional(world, REGISTRIES);
            assertTrue(partial.hasUnresolvedInput(), "原生库存只剩首罐时不能自动合并副本");
            assertEquals(1000, partial.getFluidTank(0).getFluidAmount());
            assertTrue(partial.getFluidTank(0).extract(1, Action.EXECUTE, AutomationType.EXTERNAL).isEmpty());
        } finally {
            mode.set(previous);
        }
    }

    @Test
    void staleSnapshotCannotRefillAChangedOrDrainedNativeTankEvenAfterPacking() {
        var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
        boolean previous = mode.get();
        try {
            mode.set(true);
            var source = factory();
            var original = new FluidStack(Fluids.WATER, 117);
            original.set(DataComponents.CUSTOM_NAME, Component.literal("original"));
            source.getFluidTank(0).setStack(original.copy());
            var key = MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS;
            var initial = new CompoundTag();
            source.saveAdditional(initial, REGISTRIES);
            var different = new FluidStack(Fluids.WATER, 117);
            mode.set(false);
            for (var remaining : new FluidStack[]{original.copyWithAmount(86), different, FluidStack.EMPTY}) {
                var legacy = factory();
                legacy.getFluidTank(0).setStack(remaining.copy());
                var saved = new CompoundTag();
                legacy.saveAdditional(saved, REGISTRIES);
                assertTrue(saved.contains("redstone"));
                saved.put(key, initial.get(key).copy());
                var held = factory();
                held.loadAdditional(saved, REGISTRIES);
                assertTrue(held.hasUnresolvedInput());
                assertFalse(held.productivebeesgenesis$canUpgradeProduction());
                assertTrue(held.getFluidTank(0).extract(1, Action.EXECUTE, AutomationType.EXTERNAL).isEmpty());
                var dropped = pack(held);
                var packed = dropped.get(DataComponents.BLOCK_ENTITY_DATA).copyTag();
                assertFalse(packed.contains("redstone"));
                assertTrue(packed.contains("fluid_tanks"));
                assertEquals(initial.get(key), packed.get(key));
                mode.set(true);
                var restored = factory();
                place(restored, dropped);
                assertTrue(restored.hasUnresolvedInput());
                assertTrue(FluidStack.matches(remaining, restored.getFluidTank(0).getFluid()));
                assertTrue(restored.getFluidTank(0).extract(1, Action.EXECUTE, AutomationType.EXTERNAL).isEmpty());
                var persisted = new CompoundTag();
                restored.saveAdditional(persisted, REGISTRIES);
                assertEquals(initial.get(key), persisted.get(key));
                assertEquals(packed.get("fluid_tanks"), persisted.get("fluid_tanks"));
                mode.set(false);
            }
        } finally {
            mode.set(previous);
        }
    }

    @Test
    void drainingAPackedConflictingTankCannotExposeTheSavedAmountAgain() {
        var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
        boolean previous = mode.get();
        try {
            mode.set(true);
            var water = new FluidStack(Fluids.WATER, 117);
            water.set(DataComponents.CUSTOM_NAME, Component.literal("conflicting inventory"));
            var source = factory();
            source.getFluidTank(0).setStack(water.copy());
            var key = MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS;
            var snapshot = source.saveCustomOnly(REGISTRIES).get(key);
            source.getFluidTank(0).setStack(water.copyWithAmount(86));
            var legacy = source.saveCustomOnly(REGISTRIES);
            legacy.put(key, snapshot.copy());
            for (boolean fromMulti : new boolean[]{false, true}) {
                mode.set(fromMulti);
                var held = factory();
                attachLevel(held);
                held.loadCustomOnly(legacy.copy(), REGISTRIES);
                assertTrue(held.hasUnresolvedInput());
                var packed = pack(held);
                int count = ContainerType.FLUID.getOrEmpty(packed).containers().size();
                assertEquals(fromMulti ? source.getFluidTankCount() : 1, count);
                for (int removed : List.of(31, 86)) {
                    var item = packed.copy();
                    var tank = ContainerType.FLUID.createHandler(item).getContainers().getFirst();
                    var taken = tank.extract(removed, Action.EXECUTE, AutomationType.MANUAL);
                    assertTrue(FluidStack.matches(water.copyWithAmount(removed), taken));
                    var actual = new ListTag();
                    actual.add(water.copyWithAmount(86 - removed).saveOptional(REGISTRIES));
                    for (int index = 1; index < count; index++) actual.add(FluidStack.EMPTY.saveOptional(REGISTRIES));
                    var serialized = ItemStack.parse(REGISTRIES, item.save(REGISTRIES)).orElseThrow();
                    for (boolean toMulti : new boolean[]{false, true}) {
                        mode.set(toMulti);
                        var restored = factory();
                        place(restored, serialized);
                        assertTrue(restored.hasUnresolvedInput());
                        assertTrue(restored.getFluidTanks().stream().allMatch(IExtendedFluidTank::isEmpty));
                        var saved = restored.saveCustomOnly(REGISTRIES);
                        var reloaded = factory();
                        attachLevel(reloaded);
                        reloaded.loadCustomOnly(saved, REGISTRIES);
                        var repacked = pack(reloaded);
                        assertTrue(ContainerType.FLUID.getOrEmpty(repacked).containers().stream().allMatch(FluidStack::isEmpty));
                        for (var data : List.of(saved, repacked.get(DataComponents.BLOCK_ENTITY_DATA).copyTag())) {
                            assertEquals(snapshot, data.get(key));
                            assertEquals(legacy.get("fluid_tanks"), data.get("fluid_tanks"));
                            assertEquals(actual, data.get(MultiFluidTankNbtCodec.CONFLICTING_ATTACHMENT));
                        }
                        var placedAgain = factory();
                        place(placedAgain, repacked);
                        assertTrue(placedAgain.hasUnresolvedInput());
                        assertTrue(placedAgain.getFluidTanks().stream().allMatch(IExtendedFluidTank::isEmpty));
                    }
                }
            }
        } finally {
            mode.set(previous);
        }
    }

    @Test
    void incompatibleSingleModePreservesNativePositionsAndRecoversWhenMultiReturns() {
        var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
        boolean previous = mode.get();
        try {
            mode.set(false);
            int capacity = factory().getFluidTank(0).getCapacity();
            assertTrue(capacity < Integer.MAX_VALUE);
            for (boolean sparse : new boolean[]{false, true}) {
                mode.set(true);
                var source = factory();
                int last = source.getFluidTankCount() - 1;
                assertTrue(last > 0);
                var water = new FluidStack(Fluids.WATER, sparse ? 117 : capacity + 1);
                source.getFluidTank(0).setStack(water.copy());
                var lava = new FluidStack(Fluids.LAVA, 73);
                if (sparse) source.getFluidTank(last).setStack(lava.copy());
                var initial = new CompoundTag();
                source.saveAdditional(initial, REGISTRIES);
                var packed = pack(source);
                var normal = factory();
                place(normal, packed);
                assertFalse(normal.hasUnresolvedInput(), () -> "多罐正常重装被锁定，原生=" + initial.get("fluid_tanks")
                        + "，副本=" + initial.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS));
                assertTrue(FluidStack.matches(water, normal.getFluidTank(0).getFluid()));
                if (sparse) assertTrue(FluidStack.matches(lava, normal.getFluidTank(last).getFluid()));
                mode.set(false);
                var single = factory();
                place(single, packed);
                assertTrue(single.hasUnresolvedInput());
                assertTrue(single.getFluidTank(0).extract(1, Action.EXECUTE, AutomationType.EXTERNAL).isEmpty());
                var saved = new CompoundTag();
                single.saveAdditional(saved, REGISTRIES);
                assertEquals(initial.get("fluid_tanks"), saved.get("fluid_tanks"));
                var repacked = pack(single);
                assertEquals(initial.get("fluid_tanks"), repacked.get(DataComponents.BLOCK_ENTITY_DATA).copyTag().get("fluid_tanks"));
                mode.set(true);
                var restored = factory();
                place(restored, repacked);
                assertFalse(restored.hasUnresolvedInput(), () -> "单罐保管后重装多罐仍被锁定，原生="
                        + saved.get("fluid_tanks") + "，副本=" + saved.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS));
                assertTrue(FluidStack.matches(water, restored.getFluidTank(0).getFluid()));
                if (sparse) {
                    assertTrue(FluidStack.matches(lava, restored.getFluidTank(last).getFluid()));
                    assertSame(restored.getFluidTank(last), restored.fluidOutputTankForInsert(lava));
                }
            }
        } finally {
            mode.set(previous);
        }
    }

    @Test
    void legacySingleTankRepackKeepsManualDrainAndRestoresOtherFluidOnce() {
        var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
        boolean previous = mode.get();
        try {
            mode.set(true);
            var water = new FluidStack(Fluids.WATER, 117);
            water.set(DataComponents.CUSTOM_NAME, Component.literal("original primary"));
            var lava = new FluidStack(Fluids.LAVA, 73);
            var source = factory();
            source.getFluidTank(0).setStack(water.copy());
            source.getFluidTank(source.getFluidTankCount() - 1).setStack(lava.copy());
            var legacy = source.saveCustomOnly(REGISTRIES);
            // 旧单罐存回时只保留原生 0 号，兼容副本仍有两种流体。
            var nativeTanks = legacy.getList("fluid_tanks", net.minecraft.nbt.Tag.TAG_COMPOUND);
            assertEquals(2, nativeTanks.size());
            nativeTanks.remove(1);
            mode.set(false);
            var held = factory();
            attachLevel(held);
            held.loadCustomOnly(legacy, REGISTRIES);
            assertTrue(held.hasUnresolvedInput());
            var packed = pack(held);
            mode.set(true);
            for (int removed : List.of(31, 117)) {
                var item = packed.copy();
                var tank = ContainerType.FLUID.createHandler(item).getContainers().getFirst();
                var taken = tank.extract(removed, Action.EXECUTE, AutomationType.MANUAL);
                assertTrue(FluidStack.matches(water.copyWithAmount(removed), taken));
                var restored = factory();
                place(restored, ItemStack.parse(REGISTRIES, item.save(REGISTRIES)).orElseThrow());
                var reloaded = factory();
                reloaded.loadCustomOnly(restored.saveCustomOnly(REGISTRIES), REGISTRIES);
                for (var tile : List.of(restored, reloaded)) {
                    assertFalse(tile.hasUnresolvedInput());
                    var tanks = tile.getFluidTanks();
                    assertEquals(190 - removed, tanks.stream().mapToInt(IExtendedFluidTank::getFluidAmount).sum());
                    assertTrue(tanks.stream().anyMatch(t -> FluidStack.matches(lava, t.getFluid())));
                    if (removed < 117) {
                        assertTrue(tanks.stream().anyMatch(t -> FluidStack.matches(water.copyWithAmount(86), t.getFluid())));
                    }
                }
            }
        } finally {
            mode.set(previous);
        }
    }

    @Test
    void mergingTanksSettlesPrimaryReceiptBeforeCombiningMatchingFluid() {
        var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
        boolean previous = mode.get();
        try {
            mode.set(true);
            var source = factory();
            var water = new FluidStack(Fluids.WATER, 117);
            water.set(DataComponents.CUSTOM_NAME, Component.literal("original receipt"));
            source.getFluidTank(source.getFluidTankCount() - 1).setStack(water.copyWithAmount(73));
            holdPartialFactoryDelivery(source, 0, water, 150);
            var saved = source.saveCustomOnly(REGISTRIES);
            mode.set(false);
            var single = factory();
            attachLevel(single);
            single.loadCustomOnly(saved, REGISTRIES);
            assertFalse(single.hasUnresolvedInput());
            assertTrue(FluidStack.matches(water.copyWithAmount(190), single.getFluidTank(0).getFluid()));
            var owner = OutputCustody.of(single);
            assertTrue(FluidStack.matches(water.copyWithAmount(33), owner.localFluid(0).recoveredFluid()));
            single.getEjector().tickServer();
            assertTrue(owner.save(REGISTRIES).isEmpty());
            var expected = water.copyWithAmount(223);
            assertTrue(FluidStack.matches(expected, single.getFluidTank(0).getFluid()));
            var reloaded = factory();
            attachLevel(reloaded);
            reloaded.loadCustomOnly(single.saveCustomOnly(REGISTRIES), REGISTRIES);
            reloaded.getEjector().tickServer();
            assertTrue(FluidStack.matches(expected, reloaded.getFluidTank(0).getFluid()));
            assertTrue(OutputCustody.of(reloaded).save(REGISTRIES).isEmpty());
        } finally {
            mode.set(previous);
        }
    }

    @Test
    void repackingMixedFluidInSingleModePreservesTheOriginalTailReceipt() {
        var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
        boolean previous = mode.get();
        try {
            mode.set(true);
            var source = factory();
            int last = source.getFluidTankCount() - 1;
            var water = new FluidStack(Fluids.WATER, 117);
            var lava = new FluidStack(Fluids.LAVA, 73);
            source.getFluidTank(0).setStack(water.copy());
            holdPartialFactoryDelivery(source, last, lava, 100);
            var packed = pack(source);
            mode.set(false);
            var held = factory();
            place(held, packed);
            assertTrue(held.hasUnresolvedInput());
            held.getEjector().tickServer();
            var repacked = pack(held);
            mode.set(true);
            var restored = factory();
            place(restored, repacked);
            assertFalse(restored.hasUnresolvedInput());
            assertTrue(FluidStack.matches(lava, restored.getFluidTank(last).getFluid()));
            restored.getEjector().tickServer();
            assertTrue(OutputCustody.of(restored).save(REGISTRIES).isEmpty());
            assertTrue(FluidStack.matches(water, restored.getFluidTank(0).getFluid()));
            assertTrue(FluidStack.matches(lava.copyWithAmount(100), restored.getFluidTank(last).getFluid()));
            assertEquals(217, restored.getFluidTanks().stream().mapToInt(IExtendedFluidTank::getFluidAmount).sum());
        } finally {
            mode.set(previous);
        }
    }

    private static void holdPartialFactoryDelivery(AbstractMekCentrifugeFactory source, int index,
            FluidStack received, int requested) {
        var local = OutputCustody.of(source).localFluid(index);
        assertEquals(requested, local.handoffLocalFluid(received, requested, FluidStack.EMPTY, "factory-tank:" + index, () -> {
            throw new IllegalStateException("receipt temporarily unreadable");
        }, () -> {
            source.getFluidTank(index).setStack(received.copy());
            throw new IllegalStateException("partial local delivery");
        }));
    }

    @Test
    void capacityIncreaseAfterRepackingUsesTheRemainingPhysicalInventoryOnly() {
        var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
        var capacity = ModConfig.SERVER.mekCentrifugeFluidTankCapacity;
        boolean oldMode = mode.get();
        int oldCapacity = capacity.get();
        try {
            mode.set(false);
            capacity.set(1000);
            int limit = factory().getFluidTank(0).getCapacity();
            assertTrue(limit >= 1000 && limit < Integer.MAX_VALUE - 1000);
            mode.set(true);
            var source = factory();
            int last = source.getFluidTankCount() - 1;
            var water = new FluidStack(Fluids.WATER, 1000);
            water.set(DataComponents.CUSTOM_NAME, Component.literal("packed inventory"));
            source.getFluidTank(0).setStack(water.copy());
            source.getFluidTank(last).setStack(water.copyWithAmount(limit));
            var packed = pack(source);
            mode.set(false);
            var held = factory();
            place(held, packed);
            assertTrue(held.hasUnresolvedInput());
            var repacked = pack(held);
            var fluids = ContainerType.FLUID.getOrEmpty(repacked).containers();
            assertEquals(last + 1, fluids.size());
            assertTrue(FluidStack.matches(water, fluids.getFirst()));
            assertTrue(FluidStack.matches(water.copyWithAmount(limit), fluids.get(last)));
            capacity.set(2000);
            for (int amount : new int[]{0, 300, 1000}) {
                var item = repacked.copy();
                if (amount > 0) {
                    var first = ContainerType.FLUID.createHandler(item).getContainers().getFirst();
                    assertEquals(amount, first.extract(amount, Action.EXECUTE, AutomationType.MANUAL).getAmount());
                }
                var restored = factory();
                place(restored, item);
                assertFalse(restored.hasUnresolvedInput());
                var expected = water.copyWithAmount(limit + 1000 - amount);
                assertTrue(FluidStack.matches(expected, restored.getFluidTank(0).getFluid()));
                var reloaded = factory();
                place(reloaded, pack(restored));
                assertTrue(FluidStack.matches(expected, reloaded.getFluidTank(0).getFluid()));
            }

            // 旧版单附件既可能是打包首罐，也可能是合成合并后已经抽取，不能凭副本补量。
            var legacy = repacked.copy();
            legacy.set(ContainerType.FLUID.getComponentType(), new AttachedFluids(List.of(water.copy())));
            var conflict = factory();
            place(conflict, legacy);
            assertTrue(conflict.hasUnresolvedInput());
            assertTrue(conflict.getFluidTank(0).isEmpty());
            var preserved = pack(conflict);
            var originalData = legacy.get(DataComponents.BLOCK_ENTITY_DATA).copyTag();
            var preservedData = preserved.get(DataComponents.BLOCK_ENTITY_DATA).copyTag();
            assertEquals(originalData.get("fluid_tanks"), preservedData.get("fluid_tanks"));
            assertEquals(originalData.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS),
                    preservedData.get(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS));
            mode.set(true);
            var multi = factory();
            place(multi, preserved);
            assertTrue(multi.hasUnresolvedInput());
            assertTrue(multi.getFluidTanks().stream().allMatch(IExtendedFluidTank::isEmpty));
        } finally {
            capacity.set(oldCapacity);
            mode.set(oldMode);
        }
    }

    @Test
    void packedSingleTankUsesActualRemainderAndChecksReceiptsBeforeApplyingIt() {
        var mode = ModConfig.SERVER.mekCentrifugeMultiFluidTank;
        boolean previous = mode.get();
        try {
            var water = new FluidStack(Fluids.WATER, 117);
            water.set(DataComponents.CUSTOM_NAME, Component.literal("single tank inventory"));
            for (boolean pending : new boolean[]{false, true}) {
                mode.set(false);
                var source = factory();
                if (pending) {
                    holdPartialFactoryDelivery(source, 0, water, 150);
                } else {
                    source.getFluidTank(0).setStack(water.copy());
                }
                var original = pack(source);
                var data = original.get(DataComponents.BLOCK_ENTITY_DATA).copyTag();
                assertFalse(data.contains(MekCentrifugeNbtKeys.NBT_KEY_MULTI_FLUID_TANKS));
                assertTrue(data.contains("fluid_tanks"));
                assertEquals(1, ContainerType.FLUID.getOrEmpty(original).containers().size());
                for (int amount : new int[]{31, 117}) {
                    var item = original.copy();
                    var tank = ContainerType.FLUID.createHandler(item).getContainers().getFirst();
                    assertEquals(amount, tank.extract(amount, Action.EXECUTE, AutomationType.MANUAL).getAmount());
                    var serialized = ItemStack.parse(REGISTRIES, item.save(REGISTRIES)).orElseThrow();
                    for (boolean multi : new boolean[]{false, true}) {
                        mode.set(multi);
                        var restored = factory();
                        place(restored, serialized);
                        assertFalse(restored.hasUnresolvedInput());
                        assertEquals(117 - amount, restored.getFluidTank(0).getFluidAmount());
                        if (pending) {
                            assertEquals(33, OutputCustody.of(restored).localFluid(0).amount());
                            restored.getEjector().tickServer();
                            assertFalse(OutputCustody.of(restored).blocked());
                        }
                        var reloaded = factory();
                        place(reloaded, pack(restored));
                        int expected = (pending ? 150 : 117) - amount;
                        assertEquals(expected, reloaded.getFluidTanks().stream().mapToInt(IExtendedFluidTank::getFluidAmount).sum());
                        if (expected > 0) assertTrue(FluidStack.matches(water.copyWithAmount(expected), reloaded.getFluidTank(0).getFluid()));
                    }
                }
            }
        } finally {
            mode.set(previous);
        }
    }

    @Test
    void packedBasicCentrifugeSettlesTheOriginalReceiptBeforeApplyingManuallyDrainedFluid() {
        var source = machine();
        var water = new FluidStack(Fluids.WATER, 117);
        water.set(DataComponents.CUSTOM_NAME, Component.literal("拆机前部分交付的流体"));
        var local = OutputCustody.of(source).localFluid(0);
        assertEquals(150, local.handoffLocalFluid(water, 150, FluidStack.EMPTY, "centrifuge-tank", () -> {
            throw new IllegalStateException("receipt temporarily unreadable");
        }, () -> {
            source.getFluidOutputTank().setStack(water.copy());
            throw new IllegalStateException("partial local delivery");
        }));
        var original = pack(source);
        for (int removed : List.of(31, 117)) {
            var item = original.copy();
            var tank = ContainerType.FLUID.createHandler(item).getContainers().getFirst();
            var taken = tank.extract(removed, Action.EXECUTE, AutomationType.MANUAL);
            assertTrue(FluidStack.matches(water.copyWithAmount(removed), taken));
            var restored = machine();
            place(restored, ItemStack.parse(REGISTRIES, item.save(REGISTRIES)).orElseThrow());
            assertFalse(restored.hasUnresolvedFluidState());
            assertEquals(117 - removed, restored.getFluidOutputTank().getFluidAmount());
            var owner = OutputCustody.of(restored);
            assertEquals(local.sequence(), owner.localFluid(0).sequence());
            assertTrue(FluidStack.matches(water.copyWithAmount(33), owner.localFluid(0).recoveredFluid()));
            restored.getEjector().tickServer();
            assertTrue(owner.save(REGISTRIES).isEmpty());
            var expected = water.copyWithAmount(150 - removed);
            assertFluid(expected, restored);
            var reloaded = machine();
            place(reloaded, pack(restored));
            assertFluid(expected, reloaded);
            assertTrue(OutputCustody.of(reloaded).save(REGISTRIES).isEmpty());
        }
    }

    private static ItemStack pack(TileEntityMekanism source) {
        var stack = new ItemStack(source.getBlockState().getBlock());
        source.saveToItem(stack, REGISTRIES);
        return ItemStack.parse(REGISTRIES, stack.save(REGISTRIES)).orElseThrow();
    }

    private static void attachLevel(TileEntityMekanism target) {
        var level = mock(ServerLevel.class);
        when(level.registryAccess()).thenReturn(REGISTRIES);
        when(level.getBlockState(any())).thenReturn(Blocks.AIR.defaultBlockState());
        target.setLevel(level);
    }

    private static void place(TileEntityMekanism target, ItemStack stack) {
        attachLevel(target);
        var data = stack.get(DataComponents.BLOCK_ENTITY_DATA);
        assertNotNull(data);
        assertTrue(data.loadInto(target, REGISTRIES), "物品数据未应用至离心机");
        target.applyComponentsFromItemStack(stack);
    }

    private static AbstractMekCentrifugeFactory factory() {
        var block = ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get();
        return (AbstractMekCentrifugeFactory) block.newBlockEntity(BlockPos.ZERO, block.defaultBlockState());
    }

    private static TileEntityMekCentrifuge machine() {
        var block = ModBlocks.MEK_CENTRIFUGE.get();
        return (TileEntityMekCentrifuge) block.newBlockEntity(BlockPos.ZERO, block.defaultBlockState());
    }

    private static void assertFluid(FluidStack expected, TileEntityMekCentrifuge machine) {
        var actual = machine.getFluidOutputTank().getFluid();
        assertEquals(expected.getAmount(), actual.getAmount());
        assertTrue(FluidStack.isSameFluidSameComponents(expected, actual));
    }
}
