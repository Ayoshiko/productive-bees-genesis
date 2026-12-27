package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.api.resource.RegisterResourceHostsEvent;
import com.ayoshiko.productivebeesgenesis.api.resource.RegisterResourceRecipesEvent;
import com.ayoshiko.productivebeesgenesis.api.resource.ResourceHostApi;
import com.ayoshiko.productivebeesgenesis.api.resource.ResourceProductionApi;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerReader;
import com.ayoshiko.productivebeesgenesis.port.ForgeRecipeCodecs;
import com.ayoshiko.productivebeesgenesis.resource.ResourceKey;
import com.ayoshiko.productivebeesgenesis.resource.ResourceRuntime;
import com.ayoshiko.productivebeesgenesis.util.ChancedOutput;
import com.ayoshiko.productivebeesgenesis.util.PbDataComponents;
import com.google.gson.JsonArray;
import com.mojang.authlib.GameProfile;
import cy.jdkdigital.productivebees.common.recipe.AdvancedBeehiveRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeBreedingRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeConversionRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeFishingRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeSpawningRecipe;
import cy.jdkdigital.productivebees.common.recipe.CentrifugeRecipe;
import cy.jdkdigital.productivebees.init.ModItems;
import example.resourcebees.ResourceBeeApiExample;
import example.resourcebees.ResourceBeeApiExample.Producer;
import example.resourcebees.ResourceBeeUselessExample;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.ChemicalTankBuilder;
import mekanism.api.chemical.gas.IGasHandler;
import mekanism.api.chemical.gas.IGasTank;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** Loaded only by the isolated KubeJS / Java API example profile. */
final class ScriptExamplePortSmoke {
    private static final String MOD_ID = "genesis_port_smoke";
    private static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, MOD_ID);
    private static final DeferredRegister<BlockEntityType<?>> ENTITIES = DeferredRegister.create(ForgeRegistries.BLOCK_ENTITY_TYPES, MOD_ID);
    private static final RegistryObject<Block> BLOCK = BLOCKS.register("api_producer", ProducerBlock::new);
    private static final RegistryObject<BlockEntityType<Producer>> TYPE = ENTITIES.register("api_producer",
            () -> BlockEntityType.Builder.of(ScriptExamplePortSmoke::create, BLOCK.get()).build(null));

    private ScriptExamplePortSmoke() {}

    static void register() {
        var bus = FMLJavaModLoadingContext.get().getModEventBus();
        BLOCKS.register(bus);
        ENTITIES.register(bus);
        MinecraftForge.EVENT_BUS.addListener((RegisterResourceHostsEvent event) -> ResourceBeeApiExample.registerHost(event, TYPE.get()));
        MinecraftForge.EVENT_BUS.addListener((RegisterResourceRecipesEvent event) -> {
            ResourceBeeApiExample.registerRecipe(event);
            ResourceBeeApiExample.registerCombinedCentrifuge(event);
            if (ModList.get().isLoaded("ae2")) OptionalExamples.register(event);
        });
    }

    private static Producer create(BlockPos pos, BlockState state) { return new Producer(TYPE.get(), pos, state); }

    private static final class ProducerBlock extends Block implements EntityBlock {
        ProducerBlock() { super(Properties.of()); }
        @Override public Producer newBlockEntity(BlockPos pos, BlockState state) { return create(pos, state); }
    }

    static void verify(ServerLevel level, JsonArray checks) {
        check(ModList.get().isLoaded("kubejs"), "Missing KubeJS 6");
        var resources = level.getServer().getResourceManager();
        var sources = resources.getResourceStack(ResourceLocation.parse("example:recipes/energy_production.json"));
        check(sources.size() == 1 && sources.get(0).source().getClass().getName().equals(
                "dev.latvian.mods.kubejs.script.data.VirtualKubeJSDataPack"), "Expected one virtual KubeJS recipe source: " + sources);
        var snapshot = BeeDesignerReader.snapshot(level.getServer(), ResourceLocation.parse("example:pb_water"));
        check(snapshot.document().getAsJsonObject("recipes").has("example:bee_fishing/pb_water"), "Designer lost the KubeJS fishing recipe");
        checks.add("KubeJS 6 virtual example pack and designer source, no duplicate example datapack");
        verifyScripts(level);
        checks.add("MyriadBeeEvents breeding, conversion, fishing and nest biome filters, NBT comb, probabilities, MekData and removal");
        verifyProducer(level);
        checks.add("Forge Java host bound once, credited 100 hydrogen, transferred 37, retained 63 after NBT reload and refused replay");
        if (ModList.get().isLoaded("ae2")) OptionalExamples.verify(level, checks);
    }

    private static ResourceLocation script(String name) { return ResourceLocation.parse(MOD_ID + ":script_" + name); }

    private static Recipe<?> recipe(ServerLevel level, String name) {
        return level.getRecipeManager().byKey(script(name)).orElseThrow(() -> new AssertionError("Missing script recipe " + name));
    }

    private static void verifyScripts(ServerLevel level) {
        var bee = script("bee");
        var breeding = (BeeBreedingRecipe) recipe(level, "breeding");
        check(bee.equals(breeding.offspring.get().getBeeType()) && breeding.ingredients.size() == 2,
                "Wrong script breeding result");
        var conversion = (BeeConversionRecipe) recipe(level, "conversion");
        check(bee.equals(conversion.result.get().getBeeType()) && conversion.chance == 50
                && conversion.item.test(new ItemStack(Items.AMETHYST_SHARD)), "Wrong conversion probability or input");
        var biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        var river = biomes.getHolderOrThrow(Biomes.RIVER);
        var ocean = biomes.getHolderOrThrow(Biomes.OCEAN);
        var plains = biomes.getHolderOrThrow(Biomes.PLAINS);
        var fish = (BeeFishingRecipe) recipe(level, "fishing");
        var tagFish = (BeeFishingRecipe) recipe(level, "tag_fishing");
        check(fish.biomes.equals(List.of("minecraft:river")) && fish.chance == 0.125 && fish.matches(river.value(), level)
                && !fish.matches(ocean.value(), level) && tagFish.chance == 0.25 && tagFish.matches(ocean.value(), level)
                && !tagFish.matches(river.value(), level), "Wrong fishing biome expansion or probability");
        var nest = (BeeSpawningRecipe) recipe(level, "spawning");
        var multi = (BeeSpawningRecipe) recipe(level, "list_spawning");
        var block = nest.ingredient.getItems()[0];
        check(nest.output.size() == 1 && bee.equals(nest.output.get(0).get().getBeeType())
                && nest.matches(block, ItemStack.EMPTY, ocean, level) && !nest.matches(block, ItemStack.EMPTY, river, level)
                && multi.output.size() == 2 && multi.matches(block, ItemStack.EMPTY, river, level)
                && multi.matches(block, ItemStack.EMPTY, plains, level) && !multi.matches(block, ItemStack.EMPTY, ocean, level),
                "Wrong spawning results or biome restriction");
        var produce = (AdvancedBeehiveRecipe) recipe(level, "produce");
        var products = ChancedOutput.convert(produce.getRecipeOutputs());
        var comb = products.keySet().stream().filter(s -> s.is(ModItems.CONFIGURABLE_HONEYCOMB.get())).findFirst().orElseThrow();
        check(bee.equals(PbDataComponents.getBeeType(comb)) && products.get(comb).chance() == 1 && products.size() == 2
                && products.entrySet().stream().anyMatch(e -> e.getKey().is(Items.FLINT) && e.getValue().chance() == 0.25f),
                "Wrong script beehive NBT or chance");
        var centrifuge = (CentrifugeRecipe) recipe(level, "centrifuge");
        var items = ChancedOutput.convert(centrifuge.getRecipeOutputs());
        check(centrifuge.ingredient.test(comb) && !centrifuge.ingredient.test(new ItemStack(comb.getItem()))
                && centrifuge.getProcessingTime() == 120 && centrifuge.getFluidOutputs().getFirst() == Fluids.WATER
                && centrifuge.getFluidOutputs().getSecond() == 125 && items.size() == 2
                && items.entrySet().stream().anyMatch(e -> e.getKey().is(Items.STICK) && e.getValue().chance() == 0)
                && items.entrySet().stream().anyMatch(e -> e.getKey().is(Items.FLINT) && e.getValue().chance() == 0.75f),
                "Wrong script centrifuge NBT, chance, timing or fluid");
        var mek = recipe(level, "mek_data");
        check(ResourceLocation.parse("mekanism:mek_data").equals(BuiltInRegistries.RECIPE_SERIALIZER.getKey(mek.getSerializer()))
                && mek.getResultItem(level.registryAccess()).is(Items.STICK) && mek.getIngredients().size() == 2
                && mek.getIngredients().get(1).test(new ItemStack(Items.IRON_INGOT)), "Invalid MekData recipe");
        check(level.getRecipeManager().byKey(script("delete")).isEmpty(), "Script removal failed");
        var document = BeeDesignerReader.snapshot(level.getServer(), bee).document().getAsJsonObject("recipes");
        check(document.has(script("breeding").toString()) && document.has(script("tag_fishing").toString()),
                "Designer lost custom event recipes");
        if (ModList.get().isLoaded("ae2")) {
            var replacement = (BeeFishingRecipe) recipe(level, "replace");
            var source = ForgeRecipeCodecs.source(level.getRecipeManager(), replacement);
            check(source != null && replacement.chance == 0.375 && replacement.biomes.equals(List.of("minecraft:river"))
                    && source.get("chance").getAsDouble() == 0.375
                    && source.getAsJsonArray("biomes").get(0).getAsString().equals("minecraft:river")
                    && document.getAsJsonObject(script("replace").toString()).get("chance").getAsDouble() == 0.375,
                    "KubeJS replacement inherited the original recipe's JSON");
            source.addProperty("chance", 0.0);
            check(ForgeRecipeCodecs.source(level.getRecipeManager(), replacement).get("chance").getAsDouble() == 0.375,
                    "Editing a designer copy changed the stored source");
        }
    }

    private static void verifyProducer(ServerLevel level) {
        var index = ResourceProductionApi.snapshot(level.getServer());
        var combined = ResourceLocation.parse("example:combined_centrifuging");
        check(index.forBee(ResourceBeeApiExample.BEE).size() == 1 && index.centrifugeRecipes().stream()
                .filter(h -> h.id().equals(combined)).count() == 1 && index.centrifugeForBee(ResourceLocation.parse("example:combined"))
                .value() == level.getRecipeManager().byKey(combined).orElseThrow(), "Java defaults and script overrides did not merge by ID");
        var pos = new BlockPos(8, 157, 8);
        check(level.isEmptyBlock(pos) && level.setBlockAndUpdate(pos, BLOCK.get().defaultBlockState()), "Cannot place API example");
        try {
            var player = new FakePlayer(level, new GameProfile(new UUID(0, 157), "[PBG_API]"));
            player.moveTo(pos.getX() + 1, pos.getY(), pos.getZ());
            var host = (Producer) level.getBlockEntity(pos);
            host.supply(1);
            check(!host.finishOneCycle() && host.credits() == 1 && host.nextOperation() == 0, "Unbound producer spent a credit");
            var source = ResourceHostApi.bind(player, host);
            check(source.equals(ResourceHostApi.bind(player, host)), "Repeated binding changed the account");
            try {
                ResourceHostApi.detach(player, host);
                throw new AssertionError("Detached host with paid work");
            } catch (IllegalStateException expected) {
                check("Resource host still has live work".equals(expected.getMessage()), "Unexpected detach rejection " + expected);
            }
            var key = ResourceKey.chemical(ResourceBeeApiExample.HYDROGEN);
            check(host.finishOneCycle() && !host.finishOneCycle() && host.credits() == 0 && host.nextOperation() == 1
                    && ResourceHostApi.status(host).available().equals(Map.of(key, 100L)), "Wrong Java API credit");
            var gas = new HydrogenReceiver();
            check(ResourceBeeApiExample.exportHydrogen(host, gas, 100) == 37 && gas.tank.getStored() == 37
                    && gas.tank.getType() == MekanismAPI.gasRegistry().getValue(ResourceBeeApiExample.HYDROGEN)
                    && ResourceBeeApiExample.exportHydrogen(host, gas, 100) == 0, "Partial gas handoff failed");
            var saved = host.saveWithFullMetadata();
            // Removing a live block explicitly retires its account. Replace the same type and reference in place.
            var restored = create(pos, level.getBlockState(pos));
            restored.load(saved);
            level.setBlockEntity(restored);
            check(host.isRemoved() && level.getBlockEntity(pos) == restored, "Server did not replace the saved producer");
            var status = ResourceHostApi.status(restored);
            check(source.equals(status.source()) && status.available().equals(Map.of(key, 63L)) && !status.paused()
                    && restored.credits() == 0 && restored.nextOperation() == 1 && !restored.finishOneCycle(),
                    "API producer lost state or replayed a committed cycle");
            var detached = ResourceHostApi.detach(player, restored);
            check(ResourceHostApi.status(restored).source() == null, "Idle host did not detach");
            var reclaimed = ResourceHostApi.claim(player, restored, detached);
            check(reclaimed.sourceId().equals(source.sourceId()) && reclaimed.generation() > source.generation()
                    && ResourceHostApi.status(restored).available().equals(Map.of(key, 63L)), "Reclaimed account lost its balance");
        } finally {
            level.removeBlock(pos, false);
        }
    }

    private static final class HydrogenReceiver implements IGasHandler.IMekanismGasHandler {
        private final IGasTank tank = ChemicalTankBuilder.GAS.create(37, null);
        @Override public List<IGasTank> getChemicalTanks(Direction side) { return List.of(tank); }
        @Override public void onContentsChanged() {}
    }

    private static final class OptionalExamples {
        static void register(RegisterResourceRecipesEvent event) {
            var key = appeng.api.stacks.AEItemKey.of(Items.DIAMOND);
            ResourceBeeApiExample.registerCustomAeKey(event, key.getType().getId(), key.getId(), key.toTag());
        }

        static void verify(ServerLevel level, JsonArray checks) {
            checks.add("KubeJS normal recipe event replaced a fishing recipe by ID and the designer read the new source");
            var index = ResourceProductionApi.snapshot(level.getServer());
            var key = index.forBee(ResourceLocation.parse("example_api:ae_key")).get(0).value().outputs().get(0);
            check(key.amount() == 1000 && appeng.api.stacks.AEItemKey.of(Items.DIAMOND).equals(
                    com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2GenericResourceBridge.resolve(level.registryAccess(), key.key())),
                    "Custom Java AE key failed its NBT round trip");
            checks.add("Java custom AE key registered with full type, ID and serialized identity");
            check(ModList.get().isLoaded("useless_mod"), "The AE2 script profile requires the Useless adapter");
            // Useless 20.2.5.6's optional KubeJS schema requires an id inside the JSON, absent from
            // these bundled recipes. Verify that KubeJS's generic JSON fallback actually loads them.
            for (var name : List.of("sky_dust", "charged_certus_quartz_crystal", "fluix_dust", "ender_dust",
                    "calculation_processor", "logic_processor", "engineering_processor", "certus_quartz_dust", "fluix_crystal")) {
                var id = ResourceLocation.parse("useless_mod:machine/smelter/ae2/common/" + name);
                var loaded = level.getRecipeManager().byKey(id).orElseThrow(() -> new AssertionError("Missing " + id));
                check(loaded instanceof com.sorrowmist.useless.content.recipe.AdvancedAlloyFurnaceRecipe furnace
                        && furnace.outputs().size() == 1 && furnace.outputs().get(0).getCount() == 64
                        && ResourceLocation.parse("ae2:" + name).equals(BuiltInRegistries.ITEM.getKey(furnace.outputs().get(0).getItem())),
                        "Useless recipe lost its native AE2 output after KubeJS fallback: " + id);
            }
            checks.add("All nine bundled Useless AE2 furnace recipes retained their 64-item outputs after KubeJS schema fallback");
            var before = ResourceRuntime.accounts(level.getServer()).accounts().save();
            var recipe = index.centrifugeForBee(ResourceLocation.parse("example:hydrogen"));
            var conversions = ResourceBeeUselessExample.conversions(level, recipe.id());
            check(ResourceBeeUselessExample.conversions(level, ResourceLocation.parse("example:combined_centrifuging")).isEmpty(),
                    "Mixed PB outputs were projected into a static Useless recipe");
            boolean available = ModList.get().isLoaded("appmek");
            check(conversions.size() == (available ? 2 : 0), "Useless hydrogen conversions disagree with AppMek");
            for (int i = 0; i < conversions.size(); i++) {
                var converted = conversions.get(i);
                var input = recipe.value().input(i == 1);
                var ingredient = converted.inputs().get(0).ingredient();
                var other = input.copy();
                PbDataComponents.setBeeType(other, ResourceLocation.parse("productivebees:iron"));
                check(ingredient.test(input) && !ingredient.test(other) && !ingredient.test(new ItemStack(input.getItem()))
                        && !ingredient.test(recipe.value().input(i == 0)), "Useless lost strict comb identity");
                var outputs = converted.keyOutputs();
                check(outputs.size() == 1 && outputs.get(0).what().getId().equals(ResourceBeeApiExample.HYDROGEN)
                        && outputs.get(0).amount() == (i == 0 ? 100 : 400) && converted.energy() == 2000
                        && converted.processTime() == 20, "Wrong Useless gas units, cost or duration");
                var found = ResourceBeeUselessExample.lookup(level, input);
                check(found != null && found.id().equals(converted.id()), "Useless did not select " + converted.id());
            }
            check(before.equals(ResourceRuntime.accounts(level.getServer()).accounts().save()), "Useless lookup modified account balances");
            checks.add(available ? "Useless example lookup matched NBT comb and block for 100 and 400 AppMek hydrogen without account writes"
                    : "Useless example safely skipped hydrogen without AppMek and never projected mixed PB recipes");
        }
    }
}
