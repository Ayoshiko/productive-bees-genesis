package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.apiary.ApiaryHoneyTreatFeeder;
import com.ayoshiko.productivebeesgenesis.apiary.ApiarySlotSerializer;
import com.ayoshiko.productivebeesgenesis.apiary.BeeSlot;
import com.ayoshiko.productivebeesgenesis.apiary.BeeState;
import com.ayoshiko.productivebeesgenesis.apiary.GeneSampler;
import com.ayoshiko.productivebeesgenesis.apiary.PbUpgradeConfig;
import com.ayoshiko.productivebeesgenesis.apiary.PbUpgradeInventorySlot;
import com.ayoshiko.productivebeesgenesis.apiary.PbUpgradeType;
import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.inventory.OutputFluidTank;
import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.port.ForgePbUpgrades;
import com.ayoshiko.productivebeesgenesis.resource.ResourceHiveHost;
import com.mojang.authlib.GameProfile;
import cy.jdkdigital.productivebees.common.block.AdvancedBeehive;
import cy.jdkdigital.productivebees.common.block.entity.AdvancedBeehiveBlockEntity;
import cy.jdkdigital.productivebees.common.item.BeeCage;
import cy.jdkdigital.productivebees.common.item.Gene;
import cy.jdkdigital.productivebees.common.item.HoneyTreat;
import cy.jdkdigital.productivebees.init.ModEntities;
import cy.jdkdigital.productivebees.init.ModFluids;
import cy.jdkdigital.productivebees.init.ModItems;
import cy.jdkdigital.productivebees.state.properties.VerticalHive;
import cy.jdkdigital.productivebees.util.BeeAttributes;
import io.netty.buffer.Unpooled;
import java.util.UUID;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import mekanism.common.inventory.container.sync.ISyncableData.DirtyType;
import mekanism.common.inventory.container.sync.SyncableItemStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fluids.FluidStack;

/** Exercise real Mekanism upgrade callbacks and persisted paid-output recovery in the isolated world. */
final class ApiaryProductionPortSmoke {
    private static final String BUFFER = "productivebeesgenesis_output_buffer";
    private static final String HONEY = "productivebeesgenesis_apiary_fluid";
    private static final BlockPos BLOCKED_HONEY = new BlockPos(9, 110, 14);
    private static final BlockPos ITEMS_ONLY = new BlockPos(13, 110, 14);
    private static boolean releaseTestChunk;

    private ApiaryProductionPortSmoke() {}

    static void verify(ServerLevel level) throws ReflectiveOperationException {
        verifyNativeUpgradeSlots(level);
        verifyBeeTracker();
        verifyGeneTreat(level);
        verifyHoneyRecovery(level);
        verifyNativeTankRecovery(level);
        prepareHoneyIsolation(level);
        var source = place(level, new BlockPos(8, 110, 8));
        verifyMechanicalUpgrades(source);
        verifySneakingUpgrades(level, source);
        var upgrades = source.getApiaryUpgradeHandler();
        check(!upgrades.hasGeneSamplerUpgrade() && upgrades.getGeneSamplerCount() == 0,
                "Empty apiary has a gene sampler");
        check(source.installPbUpgrade(PbUpgradeType.GENE_SAMPLER), "Could not install PB12 sampler");
        check(upgrades.hasGeneSamplerUpgrade() && upgrades.getGeneSamplerCount() == 1,
                "Sampler was not visible immediately after installation");
        var removed = source.removePbUpgrade(PbUpgradeType.GENE_SAMPLER, true);
        check(removed.size() == 1 && removed.get(0).is(ModItems.UPGRADE_BEE_SAMPLER.get()),
                "Sampler removal did not return the PB12 item");
        check(!upgrades.hasGeneSamplerUpgrade() && upgrades.getGeneSamplerCount() == 0,
                "Removed sampler remained in the upgrade cache");

        var empty = production(source.saveWithoutMetadata());
        var paid = empty.copy();
        paid.putLong("fluid_amount", 250L);
        paid.put("fluid", new FluidStack(ModFluids.HONEY.get(), 1).writeToNBT(new CompoundTag()));
        loadProduction(source, paid);
        source.getFluidTank().setStack(new FluidStack(ModFluids.HONEY.get(), source.getFluidTank().getCapacity()));
        source.setDirectAeOutputEnabled(true);
        source.getBeeSlot(0).setBeeData(ironBee());
        source.getFeederSlots().get(0).setStack(new ItemStack(Items.IRON_BLOCK));
        source.productivebeesgenesis$flushAcceleratedTicks();
        check(source.getBeeSlot(0).getState() == BeeState.WAITING_FLUID,
                "Fluid-only frozen output reported " + source.getBeeSlot(0).getState());
        var saved = production(source.saveWithoutMetadata());
        check(saved.getLong("fluid_amount") == 250 && source.getBeeSlot(0).getTicksInHive() == 0,
                "Full tank lost paid fluid or advanced the blocked bee");
        source.getFluidTank().setStack(FluidStack.EMPTY);
        source.productivebeesgenesis$flushAcceleratedTicks();
        check(source.getFluidTank().isEmpty() && production(source.saveWithoutMetadata()).getLong("fluid_amount") == 250,
                "Second accelerated flush in one real tick ran twice");

        // Retire the original paid state before handing the saved batch off to a fresh tile.
        source.getBeeSlot(0).clear();
        loadProduction(source, empty);
        check(production(source.saveWithoutMetadata()).getLong("fluid_amount") == 0,
                "The source apiary still holds the transferred batch");
        var resumed = place(level, new BlockPos(10, 110, 8));
        loadProduction(resumed, saved);
        resumed.productivebeesgenesis$flushAcceleratedTicks();
        check(resumed.getFluidTank().getFluid().getFluid() == ModFluids.HONEY.get()
                        && resumed.getFluidTank().getFluidAmount() == 250,
                "The reloaded frozen honey suffix did not enter the tank exactly once");
        var complete = production(resumed.saveWithoutMetadata());
        check(complete.getLong("fluid_amount") == 0 && !complete.contains("fluid"),
                "Committed honey was left in the paid batch");
    }

    private static CompoundTag ironBee() {
        var bee = new CompoundTag();
        bee.putString("type", "productivebees:iron");
        bee.putString("id", "productivebees:configurable_bee");
        bee.putInt("bee_behavior", 2);
        bee.putInt("bee_weather_tolerance", 2);
        return bee;
    }

    private static void prepareHoneyIsolation(ServerLevel level) {
        releaseTestChunk = level.setChunkForced(0, 0, true);
        for (var pos : java.util.List.of(BLOCKED_HONEY, ITEMS_ONLY)) {
            var tile = place(level, pos);
            if (pos.equals(ITEMS_ONLY)) {
                check(tile.installPbUpgrade(PbUpgradeType.USELESS_BYPRODUCT), "Could not suppress native honey");
            }
            tile.setDirectEjectEnabled(false);
            tile.setDirectContainerOutputEnabled(false);
            tile.getBeeSlot(0).setBeeData(ironBee());
            tile.getFeederSlots().get(0).setStack(new ItemStack(Items.IRON_BLOCK));
            var saved = tile.saveWithoutMetadata();
            saved.putString(HONEY, "unreadable honey");
            var paid = new CompoundTag();
            paid.putInt("slot", 0);
            paid.putInt("count", 4);
            paid.put("bee", ironBee());
            production(saved).getList("pending", Tag.TAG_COMPOUND).add(paid);
            tile.load(saved);
            check(tile.hasInvalidFluidData() && !tile.productionState().suspended(),
                    "The paid cycles and invalid honey must have separate owners");
            tile.productivebeesgenesis$flushAcceleratedTicks();
        }
    }

    /** Called after a complete ten-tick paid batch window, with no battery power for new work. */
    static void verifyDeferred(ServerLevel level) {
        try {
            for (var pos : java.util.List.of(BLOCKED_HONEY, ITEMS_ONLY)) {
                var tile = (TileEntityMekApiary) level.getBlockEntity(pos);
                var saved = tile.saveWithoutMetadata();
                var paid = production(saved);
                var pending = paid.getList("pending", Tag.TAG_COMPOUND);
                check(tile.hasInvalidFluidData() && "unreadable honey".equals(saved.getString(HONEY))
                                && tile.getFluidTank().isEmpty() && paid.getLong("fluid_amount") == 0
                                && paid.getList("retained", Tag.TAG_COMPOUND).isEmpty()
                                && !tile.productionState().suspended() && tile.getBeeSlot(0).getTicksInHive() == 0,
                        "Honey isolation changed the raw snapshot or generated new work at " + pos);
                int combs = tile.getOutputSlots().stream().map(slot -> slot.getStack())
                        .filter(stack -> stack.is(ModItems.CONFIGURABLE_HONEYCOMB.get())
                                && stack.getTagElement("EntityTag") != null
                                && "productivebees:iron".equals(stack.getTagElement("EntityTag").getString("type")))
                        .mapToInt(ItemStack::getCount).sum();
                if (pos.equals(BLOCKED_HONEY)) {
                    check(tile.getBeeSlot(0).getState() == BeeState.FLUID_DATA_INVALID && combs == 0
                                    && pending.size() == 1 && pending.getCompound(0).getInt("count") == 4
                                    && ironBee().equals(pending.getCompound(0).get("bee")),
                            "Paid honey work was altered while its tank was isolated: " + paid + ", state="
                                    + tile.getBeeSlot(0).getState());
                } else {
                    check(pending.isEmpty() && combs == 4,
                            "Honey quarantine blocked or duplicated item-only work: " + paid + ", combs=" + combs);
                }
            }
        } finally {
            if (releaseTestChunk) level.setChunkForced(0, 0, false);
        }
    }

    private static void verifySneakingUpgrades(ServerLevel level, TileEntityMekApiary tile) {
        var player = new FakePlayer(level, new GameProfile(new UUID(0, 122), "[PBG_Upgrades]"));
        player.setShiftKeyDown(true);
        var pos = tile.getBlockPos();
        var hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
        var hand = InteractionHand.MAIN_HAND;
        for (var rejected : java.util.List.of(ModItems.UPGRADE_BREEDING.get(), ModItems.UPGRADE_SIMULATOR.get())) {
            var stack = new ItemStack(rejected, 3);
            player.setItemInHand(hand, stack);
            check(rejected.useOn(new UseOnContext(player, hand, hit)) == InteractionResult.PASS
                            && player.getItemInHand(hand).getCount() == 3,
                    "ProductiveLib consumed a refused upgrade: " + rejected);
        }
        var upgrade = ModItems.UPGRADE_TIME.get();
        int limit = tile.getPbUpgradeLimit(PbUpgradeType.TIME);
        var stack = new ItemStack(upgrade, limit + 2);
        player.setItemInHand(hand, stack);
        check(!player.isCreative() && upgrade.useOn(new UseOnContext(player, hand, hit)) == InteractionResult.SUCCESS
                        && tile.getPbUpgradeInstalledCount(PbUpgradeType.TIME) == limit && stack.getCount() == 2,
                "Shift-use did not debit exactly the accepted time upgrades");
        check(upgrade.useOn(new UseOnContext(player, hand, hit)) == InteractionResult.PASS && stack.getCount() == 2
                        && tile.removePbUpgrade(PbUpgradeType.TIME, true).size() == limit,
                "Using a full upgrade slot consumed another upgrade");
    }

    private static void verifyNativeTankRecovery(ServerLevel level) {
        var tile = place(level, new BlockPos(11, 110, 11));
        var tank = (OutputFluidTank) tile.getFluidTank();
        int capacity = tank.getCapacity();
        var honey = new FluidStack(ModFluids.HONEY.get(), capacity + 16);
        honey.getOrCreateTag().putString("batch", "native");
        tank.setStack(new FluidStack(honey, 1));
        var nativeSnapshot = tank.serializeNBT().getCompound("stored");
        check("native".equals(nativeSnapshot.getCompound("Tag").getString("batch")), "Native honey lost its tag");
        nativeSnapshot.getCompound("Tag").putString("batch", "detached native");
        check(tank.getFluid().isFluidEqual(honey), "Editing a native tank snapshot changed the live honey");
        var item = tile.saveCustomDataForItem(level.registryAccess()).getCompound(HONEY);
        check("native".equals(item.getCompound("Fluid").getCompound("Tag").getString("batch")), "Item honey lost its tag");
        item.getCompound("Fluid").getCompound("Tag").putString("batch", "detached drop");
        check(tank.getFluid().isFluidEqual(honey), "Editing a dismantled apiary snapshot changed the live honey");
        for (boolean pendingOnly : new boolean[]{false, true}) {
            tank.setStack(honey.copy());
            var saved = tile.saveWithoutMetadata();
            saved.remove(BUFFER);
            if (pendingOnly) {
                var legacy = saved.getCompound(HONEY);
                legacy.remove("Fluid");
                legacy.putLong("PendingAmount", 75);
                legacy.put("PendingFluid", new FluidStack(honey, 1).writeToNBT(new CompoundTag()));
            } else {
                saved.remove(HONEY);
            }
            tank.setEmpty();
            tile.load(saved);
            check(tile.hasInvalidFluidData() && !tank.canExtractExternally() && !tank.canRecoverLocally()
                            && tank.extract(1, Action.EXECUTE, AutomationType.EXTERNAL).isEmpty()
                            && tank.getFluid().isFluidStackIdentical(honey),
                    "Native over-capacity honey was exposed before migration");
            tile.retryOutputData();
            var recovered = tile.saveWithoutMetadata().getCompound(HONEY);
            check(!tile.hasInvalidFluidData() && tank.canExtractExternally() && tank.canRecoverLocally()
                            && tank.getFluidAmount() == capacity && recovered.getLong("PendingAmount") == (pendingOnly ? 91 : 16)
                            && honey.isFluidEqual(FluidStack.loadFluidStackFromNBT(recovered.getCompound("PendingFluid")))
                            && tank.extract(1, Action.EXECUTE, AutomationType.EXTERNAL).getAmount() == 1,
                    "Native honey and its independent pending balance did not survive recovery");
        }

        // A saved local handoff had committed four of ten mB, before the configured tank shrank.
        var before = new FluidStack(honey, capacity + 20);
        tank.setStack(new FluidStack(honey, capacity + 24));
        var local = new CompoundTag();
        var sequence = UUID.randomUUID();
        local.putInt("version", 4);
        local.putUUID("sequence", sequence);
        local.putLong("amount", 10);
        local.putString("destination", "apiary-tank");
        local.putString("failure", "interrupted after partial deposit");
        local.putBoolean("resolved", false);
        local.put("fluid", new FluidStack(honey, 1).writeToNBT(new CompoundTag()));
        local.putLong("local_requested", 10);
        local.put("local_before", before.writeToNBT(new CompoundTag()));
        var custody = OutputCustody.of(tile);
        custody.localFluid(0).load(level.registryAccess(), local);
        var saved = tile.saveWithoutMetadata();
        saved.getCompound(HONEY).remove("PendingAmount");
        saved.getCompound(HONEY).remove("PendingFluid");
        tile.load(saved);
        check(custody.localFluidBlocked(0), "The unresolved handoff was not restored");
        tile.productivebeesgenesis$flushAcceleratedTicks();
        var recovered = custody.localFluid(0);
        check(!tile.hasInvalidFluidData() && !custody.localFluidBlocked(0) && tank.getFluidAmount() == capacity
                        && tile.saveWithoutMetadata().getCompound(HONEY).getLong("PendingAmount") == 24
                        && sequence.equals(recovered.sequence())
                        && recovered.recoveredFluid().isFluidStackIdentical(new FluidStack(honey, 6)),
                "Tank migration did not preserve the six mB owed by the original receipt");
    }

    private static void verifyMechanicalUpgrades(TileEntityMekApiary tile) {
        var effects = tile.getApiaryUpgradeHandler();
        float baseTime = effects.getTimeMultiplier();
        check(tile.getPbUpgradeInstalledCount(PbUpgradeType.SIMULATION) == 1
                        && !tile.installPbUpgrade(PbUpgradeType.SIMULATION)
                        && tile.removePbUpgrade(PbUpgradeType.SIMULATION, true).isEmpty(),
                "Built-in simulation was not read-only");
        for (var type : PbUpgradeType.values()) {
            var stack = PbUpgradeInventorySlot.getRepresentativeStack(type);
            check(!stack.isEmpty() && PbUpgradeInventorySlot.isTypeItem(stack, type), "Missing PB item for " + type);
            boolean supported = tile.isPbUpgradeSupported(type);
            check(tile.getPbUpgradeInputSlot().isItemValid(stack) == supported, "Wrong apiary input filter for " + type);
            check(PbUpgradeInventorySlot.getUpgradeType(stack) == type, "Wrong PB item mapping for " + type);
            if (!supported) {
                check(!tile.installPbUpgrade(type), "Apiary accepted an unsupported upgrade " + type);
                continue;
            }
            check(tile.installPbUpgrade(type) && effects.getInstalledUpgrades(type) == 1, "Could not install " + type);
            int timeUnits = switch (type) {
                case TIME -> 1;
                case TIME_2 -> 2;
                default -> 0;
            };
            float expectedTime = baseTime / (1 + PbUpgradeConfig.timeBonus() * timeUnits);
            check(Math.abs(effects.getTimeMultiplier() - expectedTime) < 1e-6F
                            && Math.abs(effects.getProductivityMultiplier() - (1 + type.getProductivityFactor())) < 1e-6F
                            && effects.hasCombBlockUpgrade() == (type == PbUpgradeType.BLOCK || type == PbUpgradeType.PRODUCTIVITY_4),
                    "Wrong production effects for " + type);
            var returned = tile.removePbUpgrade(type, true);
            check(returned.size() == 1 && ItemStack.isSameItemSameTags(stack, returned.get(0))
                            && effects.getInstalledUpgrades(type) == 0 && effects.getTimeMultiplier() == baseTime
                            && effects.getProductivityMultiplier() == 1 && !effects.hasCombBlockUpgrade(),
                    "Removing the upgrade left stale effects or returned a different item for " + type);
        }
        var bridge = tile.getUpgradeHandler().orElseThrow(() -> new AssertionError("Missing upgrade bridge"));
        var simulator = new ItemStack(ModItems.UPGRADE_SIMULATOR.get());
        check(!bridge.isItemValid(0, simulator) && bridge.insertItem(0, simulator, true) == simulator
                        && bridge.insertItem(0, simulator, false) == simulator,
                "The upgrade bridge consumed an implicit simulator");
        var plugin = PbUpgradeInventorySlot.getRepresentativeStack(PbUpgradeType.GENE_TYPE_ONLY).copyWithCount(3);
        check(bridge.isItemValid(0, plugin) && bridge.insertItem(0, plugin, true).getCount() == 2
                        && tile.getPbUpgradeInstalledCount(PbUpgradeType.GENE_TYPE_ONLY) == 0,
                "Simulating the single upgrade slot installed or consumed an upgrade");
        check(bridge.insertItem(0, plugin, false).getCount() == 2 && plugin.getCount() == 3
                        && tile.getPbUpgradeInstalledCount(PbUpgradeType.GENE_TYPE_ONLY) == 1
                        && bridge.insertItem(0, plugin, true) == plugin && bridge.insertItem(0, plugin, false) == plugin,
                "The single upgrade slot accepted a stack or bypassed the plugin limit");
        check(tile.removePbUpgrade(PbUpgradeType.GENE_TYPE_ONLY, true).size() == 1,
                "The simulated plugin was counted as a second installation");
    }

    private static void verifyHoneyRecovery(ServerLevel level) {
        var tile = place(level, new BlockPos(8, 110, 11));
        var tank = tile.getFluidTank();
        int capacity = tank.getCapacity();
        var honey = new FluidStack(ModFluids.HONEY.get(), capacity + 913);
        honey.getOrCreateTag().putString("batch", "legacy");
        tank.setStack(honey);
        var oversized = tile.saveWithoutMetadata();
        var fluid = oversized.getCompound(HONEY);
        fluid.putLong("PendingAmount", 5_000_000_000L);
        fluid.put("PendingFluid", new FluidStack(honey, 1).writeToNBT(new CompoundTag()));
        tile.load(oversized);
        check(tile.hasInvalidFluidData() && tile.saveWithoutMetadata().getCompound(HONEY).equals(fluid),
                "Oversized honey changed before the first recovery tick");
        tile.productivebeesgenesis$flushAcceleratedTicks();
        var recovered = tile.saveWithoutMetadata();
        var split = recovered.getCompound(HONEY);
        check(!tile.hasInvalidFluidData() && tank.getFluidAmount() == capacity && tank.getFluid().isFluidEqual(honey)
                        && split.getLong("PendingAmount") == 5_000_000_913L
                        && split.getCompound("PendingFluid").equals(fluid.getCompound("PendingFluid")),
                "Automatic honey recovery lost the excess, original tags, or pending balance");
        tile.load(recovered);
        tile.productivebeesgenesis$flushAcceleratedTicks();
        check(!tile.hasInvalidFluidData() && tile.saveWithoutMetadata().getCompound(HONEY).equals(split),
                "The same oversized inventory was recovered twice");
        for (boolean overflow : new boolean[]{true, false}) {
            var invalid = oversized.copy();
            var raw = invalid.getCompound(HONEY);
            if (overflow) raw.putLong("PendingAmount", Long.MAX_VALUE);
            else raw.getCompound("PendingFluid").getCompound("Tag").putString("batch", "different");
            tank.setStack(honey);
            tile.load(invalid);
            tile.retryOutputData();
            check(tile.hasInvalidFluidData() && tank.getFluid().isFluidStackIdentical(honey)
                            && tile.saveWithoutMetadata().getCompound(HONEY).equals(raw),
                    "A conflicting or overflowing pending balance changed the saved honey");
        }
        tank.setEmpty();
        tile.load(recovered);
        check(!tile.hasInvalidFluidData() && tile.saveWithoutMetadata().getCompound(HONEY).equals(split),
                "A valid honey snapshot did not clear the isolated recovery failure");

        // Forge 1.20.1 packs the native tank and the compatibility snapshot in BlockEntityTag.
        tank.setStack(honey.copy());
        tile.load(oversized.copy());
        var placed = repack(level, tile);
        check(placed.hasInvalidFluidData() && placed.getFluidTank().getFluid().isFluidStackIdentical(honey),
                "The block item lost oversized honey before the migration tick");
        placed.retryOutputData();
        check(!placed.hasInvalidFluidData() && placed.saveWithoutMetadata().getCompound(HONEY).equals(split),
                "Placed apiary changed the oversized honey inventory");
        var extracted = placed.getFluidTank().extract(413, Action.EXECUTE, AutomationType.EXTERNAL);
        check(extracted.isFluidStackIdentical(new FluidStack(honey, 413)), "Could not draw the recovered honey");
        var afterDrain = repack(level, placed);
        check(!afterDrain.hasInvalidFluidData()
                        && afterDrain.getFluidTank().getFluid().isFluidStackIdentical(new FluidStack(honey, capacity - 413))
                        && afterDrain.saveWithoutMetadata().getCompound(HONEY).getLong("PendingAmount") == 5_000_000_913L,
                "Repacking restored already extracted honey or debited the pending balance twice");
    }

    private static TileEntityMekApiary repack(ServerLevel level, TileEntityMekApiary tile) {
        var pos = tile.getBlockPos();
        var player = new FakePlayer(level, new GameProfile(new UUID(0, 123), "[PBG_Honey]"));
        var drops = Block.getDrops(tile.getBlockState(), level, pos, tile, player, new ItemStack(Items.DIAMOND_PICKAXE));
        check(drops.size() == 1 && drops.get(0).is(ModBlocks.MEK_APIARY.get().asItem()),
                "An apiary must pack into one item");
        var packed = ItemStack.of(drops.get(0).save(new CompoundTag()));
        level.removeBlock(pos, false);
        var placed = place(level, pos);
        check(BlockItem.updateCustomBlockEntityTag(level, player, pos, packed), "Missing packed apiary data");
        return placed;
    }

    private static void verifyNativeUpgradeSlots(ServerLevel level) {
        var block = cy.jdkdigital.productivebees.init.ModBlocks.HIVES.values().stream()
                .map(holder -> holder.get()).filter(AdvancedBeehive.class::isInstance)
                .map(AdvancedBeehive.class::cast).findFirst().orElseThrow();
        var state = block.defaultBlockState().setValue(AdvancedBeehive.EXPANDED, VerticalHive.UP);
        var hive = (AdvancedBeehiveBlockEntity) block.newBlockEntity(new BlockPos(14, 110, 8), state);
        check(hive != null, "PB12 did not construct an advanced hive");
        hive.setLevel(level);
        var inventory = hive.getUpgradeHandler().orElseThrow(() -> new AssertionError("Missing PB12 upgrade slots"));
        check(hive.acceptsUpgrades() && inventory.getSlots() >= 2 && !ForgePbUpgrades.hasAdditionalHiveOutputs(hive),
                "An empty PB12 hive reported an upgrade");
        check(!ResourceHiveHost.ready(hive), "Native PB hive must remain recovery-only for legacy resource accounts");
        check(ForgePbUpgrades.UPGRADE_CHILD.get() == ModItems.UPGRADE_BREEDING.get()
                        && ForgePbUpgrades.UPGRADE_GENE_SAMPLER.get() == ModItems.UPGRADE_BEE_SAMPLER.get(),
                "PB12 child/sampler mapping does not match beeReleasePostAction");
        inventory.setStackInSlot(0, new ItemStack(ModItems.UPGRADE_TIME.get()));
        check(!ForgePbUpgrades.hasAdditionalHiveOutputs(hive), "Time upgrade reported extra local products");
        for (var item : java.util.List.of(ModItems.UPGRADE_BREEDING.get(), ModItems.UPGRADE_BEE_SAMPLER.get())) {
            var upgrade = new ItemStack(item);
            check(inventory.isItemValid(1, upgrade), "PB12 rejected a native upgrade " + item);
            inventory.setStackInSlot(1, upgrade);
            check(hive.getUpgradeCount(item) == 1 && ForgePbUpgrades.hasAdditionalHiveOutputs(hive),
                    "PB12 extra output upgrade not detected " + item);
            inventory.setStackInSlot(1, ItemStack.EMPTY);
            check(hive.getUpgradeCount(item) == 0 && !ForgePbUpgrades.hasAdditionalHiveOutputs(hive),
                    "Removed PB12 upgrade still affected output checks " + item);
        }
    }

    private static void verifyBeeTracker() throws ReflectiveOperationException {
        var factory = ApiarySlotSerializer.class.getDeclaredMethod("beeDataTracker", BeeSlot.class);
        factory.setAccessible(true);
        var source = new BeeSlot();
        var target = new BeeSlot();
        var writer = (SyncableItemStack) factory.invoke(null, source);
        var reader = (SyncableItemStack) factory.invoke(null, target);
        var empty = writer.get();
        check(empty.is(Items.PAPER) && !empty.hasTag() && empty == writer.get(),
                "The empty bee slot did not reuse the untagged network carrier");
        var data = new CompoundTag();
        data.putString("entity", "productivebees:configurable_bee");
        data.putString("type", "productivebees:iron");
        data.putInt("bee_productivity", 3);
        source.setBeeData(data);
        var initial = writer.get();
        check(initial != empty && initial.getTag() != data && writer.get() == initial
                        && writer.isDirty() == DirtyType.DIRTY && writer.isDirty() == DirtyType.CLEAN,
                "Mekanism did not receive an independent stable bee snapshot");
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeItem(initial);
            reader.set(buffer.readItem());
            check(buffer.readableBytes() == 0 && data.equals(target.getBeeData()),
                    "Bee identity or genes were lost in the Forge network round trip");
        } finally {
            buffer.release();
        }
        data.putString("type", "productivebees:gold");
        check(writer.get() != initial && writer.isDirty() == DirtyType.DIRTY
                        && "productivebees:iron".equals(initial.getTag().getString("type")),
                "In-place type migration reused or changed a previous bee snapshot");
        reader.set(writer.get());
        check(data.equals(target.getBeeData()) && target.getBeeData() != writer.get().getTag(),
                "The client did not take ownership of the new bee data");
        source.clear();
        reader.set(writer.get());
        check(target.isEmpty() && writer.isDirty() == DirtyType.DIRTY, "Removed bee stayed visible in the menu");
    }

    private static void verifyGeneTreat(ServerLevel level) {
        // Choose the location whose real five-tick feeding window is open on this tick.
        var pos = new BlockPos(12, 110, 8);
        while (Math.floorMod(level.getGameTime() + pos.asLong(), 5) != 0) pos = pos.above();
        var apiary = place(level, pos);
        var vanilla = EntityType.BEE.create(level);
        var iron = ModEntities.CONFIGURABLE_BEE.get().create(level);
        check(vanilla != null && iron != null, "Could not create bees for the PB12 feeding probe");
        iron.setBeeType("productivebees:iron");
        iron.setDefaultAttributes();
        iron.setAttributeValue(BeeAttributes.PRODUCTIVITY, 0);
        var vanillaCage = new ItemStack(ModItems.BEE_CAGE.get());
        var ironCage = new ItemStack(ModItems.BEE_CAGE.get());
        BeeCage.captureEntity(vanilla, vanillaCage);
        BeeCage.captureEntity(iron, ironCage);
        check(apiary.releaseBeeAtSlot(0, vanillaCage) && apiary.releaseBeeAtSlot(1, ironCage),
                "Could not import a mixed PB12 and vanilla cage pair");
        apiary.setSelectedBeeSlot(0);
        var original = apiary.getBeeSlot(0).getBeeData().copy();
        var treats = new ItemStack(ModItems.HONEY_TREAT.get(), 2);
        HoneyTreat.addGene(treats, Gene.getStack(BeeAttributes.PRODUCTIVITY, 3, 1, 100));
        var input = apiary.getGeneTreatSlot();
        input.setStack(treats);
        check(!ApiaryHoneyTreatFeeder.feedGeneTreatFromSlot(apiary, 0, input.getStack(), input)
                        && input.getStack().getCount() == 2,
                "A vanilla bee consumed a gene treat without a PB12 attribute store");
        check(apiary.getBeeSlot(1).getProductivityLevel() == 0, "Wrong initial productivity for iron bee");
        apiary.productivebeesgenesis$flushAcceleratedTicks();
        check(original.equals(apiary.getBeeSlot(0).getBeeData()) && input.getStack().getCount() == 1
                        && apiary.getBeeSlot(1).getProductivityLevel() == 3,
                "Gene scheduler did not skip the selected vanilla bee and improve the PB12 bee exactly once");
        var returned = apiary.cageBeeAtSlot(1, new ItemStack(ModItems.BEE_CAGE.get()));
        check(!returned.isEmpty() && returned.getTag() != null && returned.getTag().getInt("bee_productivity") == 3
                        && "productivebees:iron".equals(returned.getTag().getString("type")),
                "Re-caging the improved bee lost its PB12 type or genes");
        verifySampledGenes(returned.getTag());
        apiary.confirmCageExtraction(1);
    }

    private static void verifySampledGenes(CompoundTag data) {
        var type = new ResourceLocation("productivebees", "iron");
        var snapshot = GeneSampler.snapshot(data, type, Integer.MAX_VALUE, false, true);
        var possible = snapshot.possible();
        check(possible.size() == 6 && possible.stream().allMatch(stack -> Gene.getPurity(stack) == 100)
                        && possible.stream().anyMatch(stack -> Gene.getAttribute(stack) == BeeAttributes.PRODUCTIVITY
                                && Gene.getValue(stack) == 3), "PB12 candidate genes did not retain productivity or purity");
        for (int cycles : new int[]{64, 257}) {
            var sampled = snapshot.sample(cycles, 47L);
            check(sampled.stream().mapToInt(ItemStack::getCount).sum() == cycles
                            && sampled.stream().allMatch(stack -> possible.stream().anyMatch(candidate ->
                                    ItemStack.isSameItemSameTags(candidate, stack))),
                    "PB12 sample count or identity differed from the declared candidates for " + cycles + " cycles");
        }
        var onlyType = GeneSampler.snapshot(data, type, Integer.MAX_VALUE, true, true).sample(257, 51L);
        check(onlyType.size() == 1 && onlyType.get(0).getCount() == 257 && Gene.getPurity(onlyType.get(0)) == 100
                        && type.toString().equals(Gene.getAttributeName(onlyType.get(0))),
                "PB12 type-only sampling did not preserve the registry id");
    }

    private static TileEntityMekApiary place(ServerLevel level, BlockPos pos) {
        level.getChunkAt(pos);
        check(level.setBlockAndUpdate(pos, ModBlocks.MEK_APIARY.get().defaultBlockState()),
                "Could not place isolated apiary fixture at " + pos);
        var tile = (TileEntityMekApiary) level.getBlockEntity(pos);
        tile.setOwnerUUID(UUID.randomUUID());
        return tile;
    }

    private static CompoundTag production(CompoundTag state) {
        var production = state.getCompound(BUFFER).getCompound("production");
        check(!production.isEmpty(), "Missing paid production snapshot");
        return production;
    }

    private static void loadProduction(TileEntityMekApiary tile, CompoundTag paid) {
        var state = tile.saveWithoutMetadata();
        state.getCompound(BUFFER).put("production", paid.copy());
        tile.load(state);
        check(!tile.productionState().suspended(), "Valid paid output did not load");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
