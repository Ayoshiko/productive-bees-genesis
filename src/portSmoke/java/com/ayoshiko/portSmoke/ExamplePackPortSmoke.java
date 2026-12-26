package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.apiary.BeeSpawnEggHelper;
import com.ayoshiko.productivebeesgenesis.apiary.ContainerFlower;
import com.ayoshiko.productivebeesgenesis.apiary.FeederSlotManager;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.resource.PbMixedProduction;
import com.ayoshiko.productivebeesgenesis.resource.ResourceHiveHost;
import com.ayoshiko.productivebeesgenesis.resource.ResourceKey;
import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeType;
import com.ayoshiko.productivebeesgenesis.resource.ResourceProductionRecipe.Output;
import com.ayoshiko.productivebeesgenesis.resource.ResourceRollPlan;
import com.ayoshiko.productivebeesgenesis.resource.ResourceRuntime;
import com.ayoshiko.productivebeesgenesis.resource.ResourceSideConfig;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import com.ayoshiko.productivebeesgenesis.util.CentrifugeRecipeIndex;
import com.ayoshiko.productivebeesgenesis.util.ChancedOutput;
import com.ayoshiko.productivebeesgenesis.util.PbDataComponents;
import com.google.gson.JsonArray;
import cy.jdkdigital.productivebees.common.entity.bee.ConfigurableBee;
import cy.jdkdigital.productivebees.common.item.BeeCage;
import cy.jdkdigital.productivebees.common.recipe.BeeBreedingRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeConversionRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeFishingRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeSpawningRecipe;
import cy.jdkdigital.productivebees.init.ModEntities;
import cy.jdkdigital.productivebees.init.ModItems;
import cy.jdkdigital.productivebees.setup.BeeReloadListener;
import cy.jdkdigital.productivebees.util.BeeAttributes;
import cy.jdkdigital.productivebees.util.BeeHelper;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fml.ModList;

/** Exercise the definitions and recipes published by the server after loading the exported ZIPs. */
final class ExamplePackPortSmoke {
    private static final Set<String> PB = Set.of("pb_copper", "pb_redstone", "pb_tag", "pb_water");
    private static final Set<String> MIXED = Set.of("mixed", "mixed_essence", "mixed_tag");
    private static final Map<String, List<String>> ADDONS = Map.of(
            "ae2", List.of("ae_key", "container_ae_key"), "ae2lt", List.of("lightning", "lightning_ehv"),
            "ars_nouveau", List.of("source"), "industrialforegoingsouls", List.of("soul"),
            "pneumaticcraft", List.of("air"), "projecte", List.of("emc"));

    private ExamplePackPortSmoke() {}

    static void verify(ServerLevel level, JsonArray checks) {
        String mode = System.getProperty("genesis.smoke.examples", "");
        if (mode.isEmpty()) return;
        boolean optional = mode.equals("optional");
        check(optional || mode.equals("core"), "Unknown example pack mode " + mode);
        var resources = level.getServer().getResourceManager();
        var direct = new TreeSet<>(List.of("energy", "copper_energy", "container_energy", "container_hydrogen", "container_water"));
        direct.addAll(MIXED);
        // The energy recipe prefix differs from its bee ID. The copper variant includes _comb in both.
        var combs = new TreeMap<>(Map.of("energy", "energy_comb", "copper_energy_comb", "copper_energy_comb",
                "hydrogen", "hydrogen", "combined", "combined"));
        var enabled = new TreeSet<String>();
        for (var addon : ADDONS.entrySet()) {
            for (var name : addon.getValue()) {
                check(resources.getResource(id("productivebees/" + name + ".json")).isPresent() == optional,
                        "Optional pack presence disagrees with " + mode + " for " + name);
                if (optional && ModList.get().isLoaded(addon.getKey())) {
                    enabled.add(addon.getKey());
                    direct.add(name);
                    if (!addon.getKey().equals("ae2")) combs.put(name, name + "_comb");
                }
            }
        }
        var bees = new TreeSet<>(direct);
        bees.addAll(PB);
        bees.addAll(combs.values());
        var actualBees = BeeReloadListener.INSTANCE.getData().keySet().stream().filter(key -> key.startsWith("example:"))
                .map(key -> key.substring("example:".length())).collect(Collectors.toSet());
        compare("bee definitions", bees, actualBees);
        var expected = new TreeMap<String, String>();
        for (String bee : bees) {
            expected.put("acquisition/" + bee, "minecraft:crafting_shapeless");
            if ((!PB.contains(bee) || bee.equals("pb_copper")) && (!bee.equals("lightning_ehv") || enabled.contains("projecte")))
                expected.put("bee_breeding/" + bee, "productivebees:bee_breeding");
            if (!PB.contains(bee) || bee.equals("pb_redstone")) expected.put("bee_conversion/" + bee, "productivebees:bee_conversion");
        }
        for (var bee : List.of("pb_water", "container_water")) expected.put("bee_fishing/" + bee, "productivebees:bee_fishing");
        for (var bee : List.of("pb_tag", "copper_energy")) expected.put("bee_spawning/" + bee, "productivebees:bee_spawning");
        for (var bee : PB) {
            expected.put(bee + "_honeycomb", "productivebees:advanced_beehive");
            expected.put(bee + "_centrifuging", "productivebees:centrifuge");
        }
        for (var bee : MIXED) expected.put(bee + "_items", "productivebees:advanced_beehive");
        expected.put("combined_items", "productivebees:centrifuge");
        for (var bee : direct) expected.put(bee + "_production", "productivebeesgenesis:resource_production");
        for (var prefix : combs.keySet()) {
            expected.put(prefix + "_honeycomb", "productivebees:advanced_beehive");
            expected.put(prefix + "_centrifuging", "productivebeesgenesis:resource_centrifuging");
        }
        var actual = new TreeMap<String, String>();
        for (var recipe : level.getRecipeManager().getRecipes()) {
            if (!example(recipe.getId())) continue;
            String path = recipe.getId().getPath();
            check(actual.put(path, String.valueOf(BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.getSerializer()))) == null,
                    "Duplicate example recipe " + path);
        }
        compare("recipe IDs", expected.keySet(), actual.keySet());
        expected.forEach((path, serializer) -> check(serializer.equals(actual.get(path)), "Wrong serializer for " + path + ": " + actual.get(path)));
        var flowers = Set.of("minecraft:copper_block", "minecraft:iron_block");
        compare("block flowers", flowers, BuiltInRegistries.BLOCK.getTag(TagKey.create(Registries.BLOCK, id("resource_flowers")))
                .orElseThrow().stream().map(h -> BuiltInRegistries.BLOCK.getKey(h.value()).toString()).collect(Collectors.toSet()));
        compare("item flowers", flowers, BuiltInRegistries.ITEM.getTag(TagKey.create(Registries.ITEM, id("resource_flowers")))
                .orElseThrow().stream().map(h -> BuiltInRegistries.ITEM.getKey(h.value()).toString()).collect(Collectors.toSet()));
        checks.add("Example " + mode + " pack with " + enabled + " enabled loaded exactly " + bees.size() + " bees, " + actual.size()
                + " recipe IDs with expected serializers and both flower tags");
        for (var path : expected.keySet()) {
            if (path.startsWith("bee_")) verifyBeeSource(level, path);
        }
        verifyFlowers(level);
        checks.add("Example breeding, conversion, fishing and nest recipes resolve their target bees, and the feeder matches block, item, tag and fluid flowers");

        var filled = new ItemStack(ModItems.BEE_CAGE.get());
        BeeCage.captureEntity(bee(level, "energy"), filled);
        check(BeeCage.isFilled(filled) && "example:energy".equals(BeeCage.getBeeType(filled)), "Example bee capture failed");
        for (var name : bees) acquisition(level, name, filled);
        checks.add("All " + bees.size() + " example egg recipes preserve PB12 EntityTag.type and reject filled and custom NBT cages before and after network sync");
        var index = ResourceRuntime.recipes(level.getServer());
        compare("direct production index", direct, index.beeTypes().stream().filter(ExamplePackPortSmoke::example)
                .map(ResourceLocation::getPath).collect(Collectors.toSet()));
        compare("centrifuge index", combs.keySet().stream().map(s -> s + "_centrifuging").collect(Collectors.toSet()),
                index.centrifugeRecipes().stream().filter(r -> example(r.id())).map(r -> r.id().getPath()).collect(Collectors.toSet()));
        for (var name : direct) verifyDirect(level, name);
        checks.add("Example direct production indexed and sampled " + direct.size() + " resource recipes including three mixed outputs and container flowers");
        for (var name : PB) verifyPb(name, honeycomb(level, name));
        for (var entry : combs.entrySet()) {
            String name = entry.getValue();
            var comb = honeycomb(level, name);
            var holder = index.centrifuge(comb);
            check(holder != null && holder.id().equals(id(entry.getKey() + "_centrifuging"))
                    && holder.equals(index.centrifugeForBee(id(name)))
                    && ResourceRuntime.centrifugeAdmission(level.getServer(), comb) == ResourceRuntime.CentrifugeAdmission.READY,
                    "Resource comb lookup for " + name);
            var recipe = holder.value();
            check(recipe.bee().equals(id(name)) && recipe.processingTime() == 20 && recipe.includePbOutputs() == name.equals("combined")
                    && recipe.units(comb) == 1 && recipe.units(recipe.input(true)) == 4 && recipe.units(foreignComb()) == 0
                    && holder.equals(index.centrifuge(recipe.input(true))), "Incorrect comb units or flags for " + name);
            verifyResource(name, recipe.outputs(), 4);
            if (recipe.includePbOutputs()) verifyPb(name, comb);
        }
        checks.add("PB12 produced typed combs for 4 PB routes and " + combs.size()
                + " Genesis routes, including 100 mB water and combined four-item plus 1000 FE outputs");
        verifyCombinedMachine(level);
        checks.add("A mechanical centrifuge consumed one combined comb, drained four item types through three slots and credited 1000 FE once");
    }

    private static void verifyCombinedMachine(ServerLevel level) {
        var pos = new BlockPos(4, 124, 4);
        var state = ModBlocks.MEK_CENTRIFUGE.get().defaultBlockState();
        check(level.isEmptyBlock(pos) && level.isEmptyBlock(pos.east()) && level.setBlockAndUpdate(pos, state),
                "Cannot place example centrifuge");
        try {
            // Leave an energy receiver next to the host for the AE2 route check, with ejection disabled.
            check(level.setBlockAndUpdate(pos.east(), state), "Cannot place example FE receiver");
            var machine = (TileEntityMekCentrifuge) level.getBlockEntity(pos);
            machine.setOwnerUUID(UUID.randomUUID());
            check(PortSmoke.receiveEnergy(machine) > 0, "Cannot power example centrifuge");
            var host = ResourceHiveHost.ensureMechanical(machine);
            check(host != null && host.reference() != null && host.account(machine).available().isEmpty(), "Missing fresh example account");
            host.setNativeOutput(machine, ResourceNativeType.ENERGY, ResourceSideConfig.ALL_SIDES, false);
            var comb = honeycomb(level, "combined");
            machine.inputSlot(0).setStack(comb.copy());
            var processor = machine.productivebeesgenesis$getPbProcessor();
            processor.setTickMultiplier(machine.getTicksForBase(20));
            check(processor.tryProcessPbRecipe(0) && machine.inputSlot(0).isEmpty(),
                    "Combined comb failed to complete, status=" + host.status() + ", lane=" + processor.getLaneState(0));
            var items = new ArrayList<ItemStack>();
            var slots = List.of(machine.primaryOutputSlot(0), machine.secondaryOutputSlot(0), machine.tertiaryOutputSlot(0));
            for (int pass = 0; pass < 2; pass++) {
                for (var slot : slots) {
                    if (slot.isEmpty()) continue;
                    items.add(slot.getStack().copy());
                    slot.setStack(ItemStack.EMPTY);
                }
                // With no pending batch the processor returns false. Only the first pass should transfer items.
                check(processor.drainCommittedPendingOutputs(0) == (pass == 0), "Unexpected combined output drain on pass " + pass);
            }
            check(counts(items).equals(Map.of(Items.IRON_NUGGET, 10, Items.RAW_IRON, 2, Items.COPPER_INGOT, 1, Items.GOLD_NUGGET, 1))
                    && slots.stream().allMatch(slot -> slot.isEmpty()) && machine.fluidOutputTank().isEmpty(), "Combined items " + items);
            check(host.account(machine).available().equals(Map.of(ResourceTypes.FE, 1000L)),
                    "Combined resource balance " + host.account(machine).available());
            host.account(machine).extract(host.reference(), ResourceTypes.FE, 1000);
        } finally {
            level.removeBlock(pos, false);
            level.removeBlock(pos.east(), false);
        }
    }

    private static void verifyBeeSource(ServerLevel level, String path) {
        var target = id(path.substring(path.indexOf('/') + 1));
        var recipe = level.getRecipeManager().byKey(id(path)).orElseThrow();
        if (recipe instanceof BeeBreedingRecipe breeding) {
            check(target.equals(breeding.offspring.get().getBeeType()) && breeding.ingredients.size() == 2
                    && breeding.ingredients.stream().allMatch(parent -> parent.get() != null && parent.get().getBeeType() != null),
                    "Missing parent or wrong offspring for " + path);
        } else if (recipe instanceof BeeConversionRecipe conversion) {
            check(target.equals(conversion.result.get().getBeeType()) && conversion.chance == 100
                    && conversion.source.get() != null && conversion.item.getItems().length > 0, "Wrong conversion for " + path);
        } else if (recipe instanceof BeeFishingRecipe fishing) {
            check(target.equals(fishing.output.get().getBeeType()) && fishing.chance == 0.05
                    && fishing.biomes.equals(List.of("minecraft:river")), "Wrong fishing output for " + path);
        } else if (recipe instanceof BeeSpawningRecipe nest) {
            check(nest.output.size() == 1 && target.equals(nest.output.get(0).get().getBeeType())
                    && nest.ingredient.getItems().length > 0, "Wrong nest output for " + path);
        } else throw new AssertionError("Unknown PB source " + path);
    }

    private static void verifyFlowers(ServerLevel level) {
        var feeder = new FeederSlotManager();
        feeder.setRegistryLookup(level::registryAccess);
        var slot = feeder.buildFeederSlots(null).get(0);
        var flowers = Map.of(Items.COPPER_BLOCK, Set.of("pb_copper", "pb_tag", "mixed_tag"),
                Items.IRON_BLOCK, Set.of("pb_tag", "mixed_tag"), Items.WATER_BUCKET, Set.of("pb_water", "container_water"),
                Items.REDSTONE, Set.of("pb_redstone", "energy", "energy_comb"), Items.IRON_INGOT, Set.of("mixed", "hydrogen"),
                Items.COPPER_INGOT, Set.of("combined", "copper_energy", "copper_energy_comb"), Items.IRON_NUGGET, Set.of("mixed_essence"));
        var tested = flowers.values().stream().flatMap(Set::stream).collect(Collectors.toSet());
        for (var entry : flowers.entrySet()) {
            slot.setStack(new ItemStack(entry.getKey()));
            for (var bee : tested) check(feeder.hasValidFlower(id(bee)) == entry.getValue().contains(bee),
                    "Feeder flower mismatch for " + bee + " with " + entry.getKey());
        }
    }

    private static void acquisition(ServerLevel level, String name, ItemStack filled) {
        var id = id("acquisition/" + name);
        var recipe = (ShapelessRecipe) level.getRecipeManager().byKey(id).orElseThrow();
        var stacks = NonNullList.withSize(9, ItemStack.EMPTY);
        for (int i = 0; i < recipe.getIngredients().size(); i++) {
            var choices = recipe.getIngredients().get(i).getItems();
            check(choices.length > 0, "Missing ingredient " + i + " of " + id);
            stacks.set(i, choices[0].copy());
        }
        stacks.set(1, new ItemStack(ModItems.HONEY_TREAT.get()));
        if (name.equals("energy") || name.equals("energy_comb")) {
            stacks.set(2, new ItemStack(Items.REDSTONE));
            check(recipe.getIngredients().size() == (name.equals("energy") ? 3 : 4), "Incorrect redstone recipe size " + id);
            if (name.equals("energy_comb")) stacks.set(3, new ItemStack(ModItems.WAX.get()));
        }
        var custom = new ItemStack(ModItems.BEE_CAGE.get());
        custom.getOrCreateTag().putInt("custom", 1);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            RecipeSerializer.SHAPELESS_RECIPE.toNetwork(buffer, recipe);
            var decoded = RecipeSerializer.SHAPELESS_RECIPE.fromNetwork(id, buffer);
            check(decoded != null && !buffer.isReadable(), "Incomplete network recipe " + id);
            for (var candidate : List.of(recipe, decoded)) {
                stacks.set(0, new ItemStack(ModItems.BEE_CAGE.get()));
                var grid = new TransientCraftingContainer(null, 3, 3, stacks);
                check(candidate.matches(grid, level), "Fresh cage rejected by " + id);
                var egg = candidate.assemble(grid, level.registryAccess());
                check(egg.is(ModItems.CONFIGURABLE_SPAWN_EGG.get()) && egg.getCount() == 1
                        && id(name).equals(BeeSpawnEggHelper.getBeeType(egg)), "Incorrect egg NBT for " + id + ": " + egg.getTag());
                for (var invalid : List.of(custom, filled)) {
                    stacks.set(0, invalid.copy());
                    check(!candidate.matches(new TransientCraftingContainer(null, 3, 3, stacks), level), "Tagged cage accepted by " + id);
                }
            }
        } finally {
            buffer.release();
        }
    }

    private static void verifyDirect(ServerLevel level, String name) {
        var id = id(name);
        var recipes = ResourceRuntime.recipes(level.getServer()).forBee(id);
        var spec = ResourceRuntime.pbCatalog(level).get(id);
        check(recipes.size() == 1 && recipes.get(0).id().equals(id(name + "_production")) && recipes.get(0).value().bee().equals(id),
                "Direct lookup for " + id);
        check(spec != null && spec.validForMechanical() && spec.mixed() == MIXED.contains(name)
                && spec.containerFlower() == name.startsWith("container_") && spec.outputs().equals(recipes.get(0).value().outputs()),
                "Mechanical catalog rejected " + id + ": " + (spec == null ? "missing" : spec.problem()));
        var sample = verifyResource(name, spec.outputs(), 1);
        if (spec.containerFlower()) {
            var flower = ContainerFlower.fromData(BeeReloadListener.INSTANCE.getData(id.toString()));
            check(flower != null && flower.minimumAmount() == (name.equals("container_ae_key") ? 16 : 1000), "Container amount for " + id);
            if (name.equals("container_water")) {
                check(flower.matches(new ItemStack(Items.WATER_BUCKET), level.registryAccess())
                        && !flower.matches(new ItemStack(Items.BUCKET), level.registryAccess()), "Water bucket flower failed");
            } else check(spec.outputs().get(0).key().equals(flower.displayResource()), "Container key for " + id);
        }
        if (spec.mixed()) {
            var items = new PbMixedProduction(spec.items(), 1, 0, false, false).sample(sample.rolls(), 17);
            var expected = name.equals("mixed_essence") ? Map.of(Items.IRON_NUGGET, 10, Items.HONEYCOMB, 1)
                    : Map.of(Items.IRON_INGOT, 1, Items.HONEYCOMB, 1);
            check(counts(items).equals(expected) && counts(BeeHelper.getBeeProduce(level, bee(level, name), false, 1)).equals(expected),
                    "Incorrect PB or mechanical mixed items for " + id + ": " + items);
        }
    }

    private static ResourceRollPlan.Sample verifyResource(String name, List<Output> outputs, int units) {
        var expected = switch (name) {
            case "hydrogen", "container_hydrogen" -> new Output(ResourceKey.chemical(ResourceLocation.parse("mekanism:hydrogen")), 100, 1);
            case "ae_key", "container_ae_key" -> {
                var data = new CompoundTag();
                data.putString("id", "minecraft:diamond");
                yield new Output(ResourceKey.aeKey(ResourceLocation.parse("ae2:i"), ResourceLocation.parse("minecraft:diamond"), data), 1, 1);
            }
            case "source", "source_comb" -> new Output(ResourceTypes.SOURCE, 100, 1);
            case "soul", "soul_comb" -> new Output(ResourceTypes.SOUL, 1, 1);
            case "lightning", "lightning_comb" -> new Output(ResourceTypes.HIGH_VOLTAGE, 1000, 1);
            case "lightning_ehv", "lightning_ehv_comb" -> new Output(ResourceTypes.EXTREME_HIGH_VOLTAGE, 1000, 1);
            case "air", "air_comb" -> new Output(ResourceTypes.AIR, 1000, 1);
            case "emc", "emc_comb" -> new Output(ResourceTypes.EMC, 1000, 1);
            default -> new Output(ResourceTypes.FE, 1000, 1);
        };
        var plan = new ResourceRollPlan(outputs, 1, 0, 17);
        var sample = plan.sampleWithRolls(1);
        check(outputs.equals(List.of(expected)) && sample.amounts().equals(Map.of(expected.key(), expected.amount()))
                && plan.sample(units).equals(Map.of(expected.key(), expected.amount() * units)), "Resource amounts for " + name + ": " + outputs);
        return sample;
    }

    private static ConfigurableBee bee(ServerLevel level, String name) {
        var bee = ModEntities.CONFIGURABLE_BEE.get().create(level);
        check(bee != null, "Cannot create configurable bee " + name);
        bee.setBeeType(id(name).toString());
        bee.setDefaultAttributes();
        bee.setAttributeValue(BeeAttributes.PRODUCTIVITY, 0);
        return bee;
    }

    private static ItemStack honeycomb(ServerLevel level, String name) {
        var stacks = BeeHelper.getBeeProduce(level, bee(level, name), false, 1);
        check(stacks.size() == 1 && stacks.get(0).is(ModItems.CONFIGURABLE_HONEYCOMB.get()) && stacks.get(0).getCount() == 1
                && id(name).equals(PbDataComponents.getBeeType(stacks.get(0))), "Incorrect PB comb or NBT for " + name + ": " + stacks);
        return stacks.get(0);
    }

    private static ItemStack foreignComb() {
        var comb = new ItemStack(ModItems.CONFIGURABLE_HONEYCOMB.get());
        PbDataComponents.setBeeType(comb, ResourceLocation.parse("productivebees:iron"));
        return comb;
    }

    private static void verifyPb(String name, ItemStack comb) {
        var recipe = CentrifugeRecipeIndex.get(id(name));
        var path = name.equals("combined") ? "combined_items" : name + "_centrifuging";
        check(recipe != null && recipe.getId().equals(id(path)) && recipe.ingredient.test(comb) && !recipe.ingredient.test(foreignComb()),
                "PB centrifuge lookup or NBT match failed for " + name);
        var outputs = new HashMap<Item, ChancedOutput>();
        ChancedOutput.convert(recipe.getRecipeOutputs()).forEach((stack, range) ->
                check(outputs.put(stack.getItem(), range) == null, "Duplicate PB item for " + name));
        if (name.equals("combined")) {
            var single = new ChancedOutput(1, 1, 1);
            check(outputs.equals(Map.of(Items.IRON_NUGGET, new ChancedOutput(10, 10, 1), Items.RAW_IRON, new ChancedOutput(2, 2, 1),
                    Items.COPPER_INGOT, single, Items.GOLD_NUGGET, single)), "Combined PB outputs " + outputs);
        } else {
            var item = switch (name) {
                case "pb_water" -> Items.CLAY_BALL;
                case "pb_redstone" -> Items.REDSTONE;
                default -> Items.COPPER_INGOT;
            };
            check(outputs.equals(Map.of(item, new ChancedOutput(1, 2, 1))), "PB item outputs for " + name + ": " + outputs);
            if (name.equals("pb_water")) {
                var fluid = recipe.getFluidOutputs();
                check(fluid != null && fluid.getFirst() == Fluids.WATER && fluid.getSecond() == 100, "PB water output " + fluid);
            }
        }
    }

    private static Map<Item, Integer> counts(List<ItemStack> stacks) {
        return stacks.stream().collect(Collectors.toMap(ItemStack::getItem, ItemStack::getCount, Integer::sum));
    }

    private static ResourceLocation id(String name) { return ResourceLocation.parse("example:" + name); }
    private static boolean example(ResourceLocation id) { return id.getNamespace().equals("example"); }

    private static void compare(String label, Set<String> expected, Set<String> actual) {
        if (expected.equals(actual)) return;
        var missing = new TreeSet<>(expected);
        missing.removeAll(actual);
        var extra = new TreeSet<>(actual);
        extra.removeAll(expected);
        throw new AssertionError("Example " + label + " missing " + missing + ", unexpected " + extra);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
