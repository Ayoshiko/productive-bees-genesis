package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.MyriadCreationsEventHandler;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerIdentity;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerSources;
import com.ayoshiko.productivebeesgenesis.port.ForgePbUpgrades;
import com.ayoshiko.productivebeesgenesis.util.PBConstants;
import com.google.gson.JsonArray;
import cy.jdkdigital.productivebees.common.block.AdvancedBeehive;
import cy.jdkdigital.productivebees.common.block.entity.AdvancedBeehiveBlockEntity;
import cy.jdkdigital.productivebees.common.block.entity.AdvancedBeehiveBlockEntityAbstract;
import cy.jdkdigital.productivebees.common.entity.bee.ConfigurableBee;
import cy.jdkdigital.productivebees.common.item.BeeCage;
import cy.jdkdigital.productivebees.init.ModBlocks;
import cy.jdkdigital.productivebees.init.ModEntities;
import cy.jdkdigital.productivebees.init.ModItems;
import cy.jdkdigital.productivebees.setup.BeeReloadListener;
import cy.jdkdigital.productivebees.state.properties.VerticalHive;
import cy.jdkdigital.productivebees.util.BeeAttributes;
import cy.jdkdigital.productivebees.util.BeeHelper;
import cy.jdkdigital.productivelib.event.BeeReleaseEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity.BeeReleaseStatus;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;

/** Exercises PB12's own inhabitant storage, clock, release events and entity serialization. */
final class PbIdentityPortSmoke {
    private static final BlockPos POS = new BlockPos(90, 110, 11);
    private static final String OLD = "productivebees:iron";
    private static final String NEXT = "genesis_port_smoke:recovered";
    private static final String HEALTHY = "productivebees:gold";
    private static final String MYRIAD = PBConstants.MYRIADCREATIONS_TYPE_STRING;
    private static final int PERIOD = 97;

    private PbIdentityPortSmoke() {}

    static void verify(ServerLevel level, JsonArray checks) {
        var original = BeeReloadListener.INSTANCE.getData();
        var retired = BeeDesignerSources.deleted;
        boolean enabled = MyriadCreationsEventHandler.isMyriadCreationsEnabled();
        check(original.containsKey(OLD) && original.containsKey(HEALTHY) && !original.containsKey(NEXT),
                "Unexpected PB12 bee definitions for the identity probe");
        var block = ModBlocks.HIVES.values().stream().map(holder -> holder.get())
                .filter(AdvancedBeehive.class::isInstance).map(AdvancedBeehive.class::cast).findFirst().orElseThrow();
        var releases = new ArrayList<BeeReleaseEvent>();
        Consumer<BeeReleaseEvent> record = event -> {
            if (event.getLevel() == level && event.getBlockEntity().getBlockPos().equals(POS)) releases.add(event);
        };
        check(level.isEmptyBlock(POS) && level.setBlockAndUpdate(POS, block.defaultBlockState()),
                "Cannot place the PB12 identity hive");
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, BeeReleaseEvent.class, record);
        try {
            var hive = (AdvancedBeehiveBlockEntity) level.getBlockEntity(POS);
            check(hive != null && !hive.isSim(), "Expected an ordinary PB12 hive");
            // Use a real recipe-bearing bee so a failed migration cannot silently produce the old recipe.
            var broken = new HashMap<>(original);
            var old = original.get(OLD).copy();
            old.putBoolean("selfbreed", true);
            old.putString(BeeDesignerIdentity.TARGET, NEXT);
            broken.put(OLD, old);
            BeeReloadListener.INSTANCE.setData(broken);
            MyriadCreationsEventHandler.publishEnabled(false);
            var held = verifyHeldEntity(level, old);
            var cage = new ItemStack(ModItems.BEE_CAGE.get());
            BeeCage.captureEntity(held, cage);
            var packed = ItemStack.of(cage.save(new CompoundTag()));
            check(OLD.equals(BeeCage.getBeeType(packed)), "PB12 cage lost the unresolved identity");
            verifySavedBee((ConfigurableBee) BeeCage.getEntityFromStack(packed.copy(), level, true), OLD);
            verifyMixedHive(level, hive, releases);
            checks.add("PB12 ordinary departure preserves disabled Myriad and unresolved residents, including emergency retrieval and hive NBT");

            MyriadCreationsEventHandler.publishEnabled(true);
            tick(level, hive);
            verifyResident(hive, 0, MYRIAD, 17 + PERIOD);
            verifyResident(hive, 1, OLD, 37);
            var repaired = new HashMap<>(broken);
            repaired.put(NEXT, original.get(OLD).copy());
            BeeReloadListener.INSTANCE.setData(repaired);
            DesignerItemIdentityPortSmoke.verify(packed, OLD, NEXT, checks);
            tick(level, hive);
            verifyResident(hive, 0, MYRIAD, 17 + 2 * PERIOD);
            verifyResident(hive, 1, NEXT, 37 + PERIOD);
            var restored = hive.saveWithoutMetadata();
            hive.load(restored.copy());
            verifyResident(hive, 1, NEXT, 37 + PERIOD);
            check(held.getBeeType().equals(NEXT) && held.getNBTData().equals(repaired.get(NEXT)),
                    "PB12 entity did not resolve the repaired identity");
            verifySavedBee(held, NEXT);
            verifySavedBee((ConfigurableBee) BeeCage.getEntityFromStack(packed.copy(), level, true), NEXT);
            check(BeeHelper.getBreedingRecipes(new BeeHelper.IdentifierInventory(OLD, NEXT), level).stream()
                            .anyMatch(recipe -> recipe.getId().getPath().equals("bee_breeding_recovered_self")),
                    "Breeding chamber did not resolve an old parent ID after repair");
            held.tick();
            check(held.getEntityData().get(ConfigurableBee.TYPE).equals(NEXT), "Restored entity did not resume its tick");
            hive.emptyAllLivingFromHive(null, hive.getBlockState(), BeeReleaseStatus.EMERGENCY);
            check(hive.getBeeList().isEmpty(), "Recovered residents could not exit the hive");
            checks.add("PB12 entity, cage, picked egg and hive retain suspended identity, then resume with preserved genes, clocks and breeding");

            BeeReloadListener.INSTANCE.setData(original);
            verifyRetirement(level, block, hive, releases);
            checks.add("Retired PB12 bees pause simulated work, allow completed nectar delivery and resume after restoration");
        } finally {
            MyriadCreationsEventHandler.publishEnabled(enabled);
            BeeDesignerSources.deleted = retired;
            if (BeeReloadListener.INSTANCE.getData() != original) BeeReloadListener.INSTANCE.setData(original);
            BeeDesignerIdentity.generation();
            MinecraftForge.EVENT_BUS.unregister(record);
            releases.forEach(event -> event.getBee().discard());
            level.removeBlock(POS, false);
        }
    }

    private static ConfigurableBee verifyHeldEntity(ServerLevel level, CompoundTag definition) {
        check(BeeDesignerIdentity.failure(OLD) != null, "Missing bee migration target was accepted");
        var held = bee(level, OLD);
        check(Component.Serializer.toJson(held.getName()).contains("designer.status.identity_suspended"),
                "PB12 held bee did not display its identity warning");
        held.setAge(-300);
        held.internalSetHasNectar(true);
        held.setHasConverted(true);
        held.breathCollectionCooldown = 37;
        held.setCustomName(Component.literal("PBG held iron"));
        var saved = verifySavedBee(held, OLD);
        var loaded = bee(level, HEALTHY);
        loaded.load(saved.copy());
        check(loaded.getUUID().equals(held.getUUID()) && loaded.getBeeName().equals("iron")
                        && loaded.getNBTData().equals(definition), "PB12 lost retained entity metadata");
        var egg = loaded.getPickedResult(new EntityHitResult(loaded));
        check(egg.is(ModItems.CONFIGURABLE_SPAWN_EGG.get()) && egg.getTagElement("EntityTag") != null
                        && OLD.equals(egg.getTagElement("EntityTag").getString("type")), "PB12 lost the held bee's egg identity");
        loaded.isInvulnerableTo(level.damageSources().wither());
        int before = loaded.tickCount;
        loaded.tick();
        check(before == loaded.tickCount && loaded.getBreedingIngredient().isEmpty() && !loaded.canSelfBreed()
                        && BeeHelper.getBeeProduce(level, loaded, false, 1).isEmpty(), "Held PB12 bee continued working");
        check(BeeHelper.getBreedingRecipes(new BeeHelper.IdentifierInventory(OLD, OLD), level).isEmpty()
                        && BeeHelper.getBreedingResult(loaded, held, level) == null,
                "PB12 generated a self-breeding recipe for unresolved parents");
        verifySavedBee(loaded, OLD);
        return loaded;
    }

    private static CompoundTag verifySavedBee(ConfigurableBee bee, String type) {
        var saved = bee.saveWithoutId(new CompoundTag());
        check(type.equals(saved.getString("type")) && saved.getInt("Age") == -300 && saved.getBoolean("HasNectar")
                        && saved.getBoolean("HasConverted") && saved.getInt("breathCollectionCooldown") == 37
                        && saved.getInt("bee_productivity") == 3 && bee.hasCustomName()
                        && bee.getCustomName().getString().equals("PBG held iron"), "Lost PB12 bee data for " + type);
        return saved;
    }

    private static void verifyMixedHive(ServerLevel level, AdvancedBeehiveBlockEntity hive, List<BeeReleaseEvent> releases) {
        add(level, hive, MYRIAD, 17, true);
        add(level, hive, HEALTHY, 1001, false);
        add(level, hive, OLD, 37, true);
        var before = ForgePbUpgrades.occupants(hive);
        var retained = List.of(before.get(0), before.get(2));
        tick(level, hive);
        check(releases.size() == 1 && releases.get(0).getBeeState() == BeeReleaseStatus.BEE_RELEASED
                        && type(releases.get(0)).equals(HEALTHY), "Healthy PB12 resident did not leave the mixed hive");
        check(ForgePbUpgrades.occupants(hive).equals(retained), "Mixed PB12 hive lost or advanced a suspended resident");
        for (var resident : hive.getBeeList()) {
            AdvancedBeehiveBlockEntityAbstract.simulateBee(level, POS, hive.getBlockState(), hive, resident);
        }
        hive.emptyAllLivingFromHive(null, hive.getBlockState(), BeeReleaseStatus.HONEY_DELIVERED);
        check(releases.size() == 1 && ForgePbUpgrades.occupants(hive).equals(retained),
                "Direct simulation or delivery consumed a suspended resident");
        var saved = hive.saveWithoutMetadata();
        hive.emptyAllLivingFromHive(null, hive.getBlockState(), BeeReleaseStatus.EMERGENCY);
        check(hive.getBeeList().isEmpty() && releases.size() == 3
                        && releases.subList(1, 3).stream().allMatch(e -> e.getBeeState() == BeeReleaseStatus.EMERGENCY)
                        && type(releases.get(1)).equals(MYRIAD) && type(releases.get(2)).equals(OLD),
                "PB12 emergency retrieval lost a suspended bee or its identity");
        releases.forEach(event -> event.getBee().discard());
        hive.load(saved.copy());
        check(ForgePbUpgrades.occupants(hive).equals(retained), "PB12 hive save/load changed held data");
    }

    private static void verifyRetirement(ServerLevel level, AdvancedBeehive block, AdvancedBeehiveBlockEntity hive,
                                         List<BeeReleaseEvent> releases) {
        var previous = BeeDesignerSources.deleted;
        var deleted = new HashSet<>(previous);
        deleted.add(ResourceLocation.parse(HEALTHY));
        BeeDesignerSources.deleted = Set.copyOf(deleted);
        check(BeeHelper.getBreedingRecipes(new BeeHelper.IdentifierInventory(HEALTHY, HEALTHY), level).isEmpty(),
                "Breeding chamber accepted a retired parent");
        var state = block.defaultBlockState().setValue(AdvancedBeehive.EXPANDED, VerticalHive.UP);
        var simulated = (AdvancedBeehiveBlockEntity) block.newBlockEntity(POS, state);
        check(simulated != null, "Missing PB12 simulation hive");
        simulated.setLevel(level);
        simulated.getUpgradeHandler().orElseThrow(AssertionError::new).setStackInSlot(0, new ItemStack(ModItems.UPGRADE_SIMULATOR.get()));
        check(simulated.isSim(), "PB12 simulator was not active");
        add(level, simulated, HEALTHY, 23, true);
        add(level, simulated, OLD, 41, false);
        int count = releases.size();
        tick(level, simulated);
        AdvancedBeehiveBlockEntityAbstract.simulateBee(level, POS, state, simulated, simulated.getBeeList().get(0));
        verifyResident(simulated, 0, HEALTHY, 23);
        verifyResident(simulated, 1, OLD, 41 + PERIOD);
        check(releases.size() == count, "Retired PB12 resident completed simulated work");
        add(level, hive, HEALTHY, 1001, true);
        tick(level, hive);
        check(hive.getBeeList().isEmpty() && releases.size() == count + 1
                        && releases.get(count).getBeeState() == BeeReleaseStatus.HONEY_DELIVERED
                        && type(releases.get(count)).equals(HEALTHY), "Retirement blocked a completed PB12 delivery");
        BeeDesignerSources.deleted = previous;
        tick(level, simulated);
        verifyResident(simulated, 0, HEALTHY, 23 + PERIOD);
    }

    private static ConfigurableBee bee(ServerLevel level, String type) {
        var bee = ModEntities.CONFIGURABLE_BEE.get().create(level);
        check(bee != null, "Missing PB12 configurable bee");
        bee.setBeeType(type);
        bee.setDefaultAttributes();
        bee.setAttributeValue(BeeAttributes.PRODUCTIVITY, 3);
        return bee;
    }

    private static void add(ServerLevel level, AdvancedBeehiveBlockEntity hive, String type, int ticks, boolean nectar) {
        var resident = bee(level, type);
        resident.internalSetHasNectar(nectar);
        var data = new CompoundTag();
        check(resident.save(data), "Could not save the PB12 resident");
        data.putInt("bee_behavior", 2);
        data.putInt("bee_weather_tolerance", 2);
        hive.addBee(data, ticks, 1000, POS.below(), type);
    }

    private static void tick(ServerLevel level, AdvancedBeehiveBlockEntity hive) {
        for (int tick = 0; tick < PERIOD; tick++) {
            AdvancedBeehiveBlockEntityAbstract.tick(level, POS, hive.getBlockState(), hive);
        }
    }

    private static void verifyResident(AdvancedBeehiveBlockEntity hive, int slot, String type, int ticks) {
        var resident = hive.getBeeList().get(slot);
        check(type.equals(resident.nbt.getString("type")) && resident.nbt.getInt("bee_productivity") == 3
                        && resident.ticksInHive == ticks && resident.minOccupationTicks == 1000,
                "Wrong PB12 identity, gene or occupation clock at " + slot + " for " + type + ": " + resident);
    }

    private static String type(BeeReleaseEvent event) {
        return ((ConfigurableBee) event.getBee()).getBeeType();
    }

    private static void check(boolean passed, String detail) {
        if (!passed) throw new AssertionError(detail);
    }
}
